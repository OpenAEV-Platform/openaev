package io.openaev.service.account;

import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Group;
import io.openaev.database.model.Token;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.service.TenantGroupService;
import io.openaev.service.TenantRoleService;
import io.openaev.service.UserGroupMembershipService;
import io.openaev.service.UserService;
import io.openaev.service.tenants.TenantUserService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The accounts the platform provisions for a machine, never for a person: always {@link
 * UserType#SERVICE}, never admin. A subclass gets its account only through {@link
 * #provisionAccount}, which creates it or converges the existing one: it has no other way to build
 * or change the account, so it cannot leave it a standard user ({@code
 * ServiceAccountProvisioningArchTest} refuses a subclass that tries).
 */
public abstract class ServiceAccountPrivilegeService extends AbstractPrivilegeService {

  protected ServiceAccountPrivilegeService(
      TenantRoleService tenantRoleService,
      TenantGroupService tenantGroupService,
      UserService userService,
      TenantUserService tenantUserService,
      MarkingClearanceCacheManager markingClearanceCacheManager,
      TenantWriteScopeResolver writeScopeResolver,
      UserGroupMembershipService userGroupMembershipService) {
    super(
        tenantRoleService,
        tenantGroupService,
        userService,
        tenantUserService,
        markingClearanceCacheManager,
        writeScopeResolver,
        userGroupMembershipService);
  }

  /** What happens to the tokens of an account that already exists. A new account gets its token. */
  protected enum TokenPolicy {
    KEEP,
    ADD,
    REPLACE
  }

  protected record AccountIdentity(String email, String firstname, String lastname) {}

  /**
   * Provisions the account in {@code tenantId}: creates it, or converges {@code existing}
   * (attributes, {@code group} as its only group), applies {@code policy} to the tokens of an
   * existing account, attaches it to the tenant and saves it. {@code token} is the first token of a
   * new account, and the one {@code ADD} and {@code REPLACE} give an existing one.
   */
  protected final User provisionAccount(
      String tenantId,
      Group group,
      AccountIdentity identity,
      Optional<User> existing,
      String token,
      TokenPolicy policy) {
    User user;
    if (existing.isPresent()) {
      user = existing.get();
      applyServiceAccountAttributes(user, identity, group);
      applyTokenPolicy(user, token, policy);
    } else {
      user =
          userService.createInternalServiceAccount(
              identity.email(), identity.firstname(), identity.lastname(), token);
      joinGroupAsNewAccount(user, group);
    }
    tenantUserService.attachToTenant(user.getId(), tenantId);
    userService.saveUser(user);
    return user;
  }

  /**
   * Deletes every token of the account and drops them from its token list too, so a later save of
   * the account in the same persistence context never merges a deleted token back. False when it
   * had none.
   */
  protected final boolean deleteTokens(User user) {
    List<Token> tokens = new ArrayList<>(user.getTokens());
    tokens.forEach(userService::deleteUserToken);
    user.getTokens().removeAll(tokens);
    return !tokens.isEmpty();
  }

  private void applyTokenPolicy(User user, String token, TokenPolicy policy) {
    switch (policy) {
      case KEEP -> {}
      case ADD -> userService.createUserToken(user, token);
      case REPLACE -> {
        deleteTokens(user);
        userService.createUserToken(user, token);
      }
    }
  }

  /**
   * Gives an existing account its attributes and makes {@code group} its only group of the scope.
   * The membership is written first and the account reloaded before any attribute changes, so the
   * update event published when they are written carries the groups the account holds now.
   */
  private void applyServiceAccountAttributes(User user, AccountIdentity identity, Group group) {
    boolean groupsChanged = makeOnlyMembershipOf(user, group);
    userService.reloadUser(user);
    user.setFirstname(identity.firstname());
    user.setLastname(identity.lastname());
    user.setEmail(identity.email());
    user.setAdmin(false);
    user.setType(UserType.SERVICE);
    // The markings a user sees are cached from their groups: refresh them when the groups change.
    if (groupsChanged) {
      markingClearanceCacheManager.evictForUser(user.getId());
    }
  }

  /**
   * Puts a new account in {@code group}. Nobody else can hold a membership row of an account that
   * is not written yet, so its group is set in memory before its first flush, like the auto-assign
   * groups of a new user, and the event of its creation carries it.
   */
  private static void joinGroupAsNewAccount(User newAccount, Group group) {
    newAccount.getUnscopedGroups().add(group);
  }

  /**
   * Makes {@code user}'s whole membership exactly {@code group}: adds it if missing and removes
   * every other group the user currently holds, one {@code users_groups} row at a time through
   * {@link UserGroupMembershipService}, rather than a blanket collection replace that would
   * recreate every tenant's membership row from this one read. Returns whether anything changed.
   */
  private boolean makeOnlyMembershipOf(User user, Group group) {
    List<String> otherGroupIds =
        user.getUnscopedGroups().stream()
            .map(Group::getId)
            .filter(id -> !id.equals(group.getId()))
            .toList();
    boolean changed = userGroupMembershipService.addMembership(user.getId(), group.getId());
    for (String otherGroupId : otherGroupIds) {
      changed |= userGroupMembershipService.removeMembership(user.getId(), otherGroupId);
    }
    return changed;
  }
}

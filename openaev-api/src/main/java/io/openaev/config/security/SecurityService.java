package io.openaev.config.security;

import static io.jsonwebtoken.lang.Strings.hasText;
import static java.util.Optional.ofNullable;
import static org.springframework.util.StringUtils.hasLength;

import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.UserMappingService;
import io.openaev.service.UserService;
import io.openaev.service.user_events.UserEventService;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SecurityService {

  public static final String OPENAEV_PROVIDER_PATH_PREFIX = "openaev.provider.";
  public static final String ROLES_ADMIN_PATH_SUFFIX = ".roles_admin";
  public static final String GROUPS_MANAGEMENT_SUFFIX = ".groups_management";
  public static final String ALL_ADMIN_PATH_SUFFIX = ".all_admin";
  public static final String AUDIENCE_PATH = ".audience";
  public static final String TENANT_ID_SUFFIX = ".tenant_id";
  public static final String REGISTRATION_ID = "registration_id";

  private final UserRepository userRepository;
  private final UserService userService;
  private final UserMappingService userMappingService;
  private final Environment env;
  private final UserEventService userEventService;
  private final TenantRepository tenantRepository;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final TenantScopedTransaction tenantScopedTransaction;

  @Transactional(rollbackFor = Exception.class)
  public User userManagement(
      String emailAttribute,
      String registrationId,
      List<String> roles,
      List<String> groups,
      String firstName,
      String lastName) {
    String email = ofNullable(emailAttribute).orElseThrow();
    List<String> adminRoles = getAdminRoles(registrationId);
    boolean allAdmin = isAllAdmin(registrationId);
    boolean adminConfigured = allAdmin || !adminRoles.isEmpty();
    boolean isAdmin = allAdmin || adminRoles.stream().anyMatch(roles::contains);
    if (hasLength(email)) {
      String groupsManagementObject =
          env.getProperty(
              OPENAEV_PROVIDER_PATH_PREFIX + registrationId + GROUPS_MANAGEMENT_SUFFIX,
              String.class,
              "");
      // Widened before the user is loaded: User.groups is an EAGER association over groups, so
      // loading the user below reads it under whatever scope is set at THIS point, not whatever
      // is set later. A projection, never findByEmailIgnoreCase(email).getTenants(), keeps that
      // read itself from triggering the same eager load out of scope.
      tenantScopedTransaction.setScopeOnCurrentTransaction(
          TxCtx.forTenants(
              loginGroupScopeTenantIds(registrationId, email, groupsManagementObject)));
      Optional<User> optionalUser = userRepository.findByEmailIgnoreCase(email);
      // If user not exists, create it
      if (optionalUser.isEmpty()) {
        User user =
            this.userService.createInternalUser(
                email, firstName, lastName, UUID.randomUUID().toString());
        this.userEventService.createUserCreatedEvent(user, registrationId);
        userEventService.createLoginSuccessEvent(user);
        return mapGroupsAttachTenantAndSave(
            registrationId, user, groups, adminConfigured, isAdmin, groupsManagementObject);
      } else {
        // If user exists, update it
        User currentUser = optionalUser.get();
        currentUser.setFirstname(firstName);
        currentUser.setLastname(lastName);
        if (adminConfigured && !isAdmin && !User.ADMIN_UUID.equals(currentUser.getId())) {
          currentUser.setAdmin(false);
        }
        userEventService.createLoginSuccessEvent(currentUser);
        return mapGroupsAttachTenantAndSave(
            registrationId, currentUser, groups, adminConfigured, isAdmin, groupsManagementObject);
      }
    }
    return null;
  }

  // -- UTILS --

  public String getAudience(@NotBlank final String registrationId) {
    String rolesPathConfig = OPENAEV_PROVIDER_PATH_PREFIX + registrationId + AUDIENCE_PATH;
    return env.getProperty(rolesPathConfig, String.class, "");
  }

  // -- PRIVATE --

  /**
   * Attaches the user to the tenant configured for this identity provider, and returns that tenant
   * ID when the user just entered it. Returns empty when nothing was attached, so a group
   * deliberately removed from the user is never re-granted on a later login.
   */
  private Optional<String> attachTenant(String registrationId, User user) {
    String tenantId = providerTenantId(registrationId);
    boolean alreadyAttached = user.getTenants().stream().anyMatch(t -> t.getId().equals(tenantId));
    if (alreadyAttached) {
      return Optional.empty();
    }
    if (!tenantRepository.existsById(tenantId)) {
      log.warn("SSO tenant ID '{}' configured but not found in database", tenantId);
      return Optional.empty();
    }
    Tenant tenant = tenantRepository.getReferenceById(tenantId);
    user.getTenants().add(tenant);
    return Optional.of(tenantId);
  }

  private String providerTenantId(String registrationId) {
    String configuredTenantId =
        env.getProperty(
            OPENAEV_PROVIDER_PATH_PREFIX + registrationId + TENANT_ID_SUFFIX, String.class, "");
    return hasText(configuredTenantId) ? configuredTenantId : Tenant.DEFAULT_TENANT_UUID;
  }

  /**
   * Maps the SSO groups on the user, attaches the tenant of the identity provider, grants its
   * auto-assign groups, puts admins in its "Admin" group and saves the user.
   *
   * <p>None of this runs under a request or a {@code TenantScopedTransaction}: the login success
   * handler calls into an ordinary {@code @Transactional} method with no {@code TxCtx}, so {@code
   * groups} would otherwise be read and written with no scope at all, which fails closed on every
   * tenant group (an SSO admin never enrolled, a revoke that finds nothing to remove). The scope
   * {@link #userManagement} already set, before loading {@code user}, covers the provider's own
   * tenant, every tenant a configured mapping names, and every tenant the user already belonged to
   * at that point, so a revoke sees the membership rows it must remove.
   */
  private User mapGroupsAttachTenantAndSave(
      String registrationId,
      User user,
      List<String> groups,
      boolean adminConfigured,
      boolean isAdmin,
      String groupsManagementObject) {
    userMappingService.mapCurrentUserWithGroup(groupsManagementObject, user, groups);
    Optional<String> attachedTenantId = attachTenant(registrationId, user);
    attachedTenantId.ifPresent(
        tenantId -> userService.assignAutoAssignGroups(user.getId(), List.of(tenantId)));
    if (adminConfigured) {
      userMappingService.mapAdminGroup(user, providerTenantId(registrationId), isAdmin);
    }
    // The membership rows were written in SQL and left the loaded groups as they were before:
    // reloaded, so the event of the user carries the groups the login left.
    userService.reloadUser(user);
    // From its first SSO login, the identity provider owns the sign-in of the account.
    user.setSsoManaged(true);
    user.setPasswordChangeRequired(false);
    User savedUser = this.userService.saveUser(user);
    // The new membership is only flushed at commit, but granting the auto-assign groups already
    // cached the user's tenants without it (JDBC read), which would deny every request in the
    // tenant until the entry expires. The eviction runs again after commit.
    attachedTenantId.ifPresent(
        tenantId -> tenantMembershipCacheManager.evict(savedUser.getId(), tenantId));
    return savedUser;
  }

  /**
   * See {@link #mapGroupsAttachTenantAndSave}: the tenants this login's group part must scope,
   * computed before {@code user} is loaded (a projection, so it does not itself trigger {@code
   * User.groups}'s eager load out of scope).
   */
  private Set<String> loginGroupScopeTenantIds(
      String registrationId, String email, String groupsManagementObject) {
    Set<String> tenantIds = new LinkedHashSet<>();
    tenantIds.add(providerTenantId(registrationId));
    tenantIds.addAll(userMappingService.configuredMappingTenantIds(groupsManagementObject));
    tenantIds.addAll(userRepository.findTenantIdsByEmailIgnoreCase(email));
    return tenantIds;
  }

  private List<String> getAdminRoles(@NotBlank final String registrationId) {
    String rolesAdminConfig =
        OPENAEV_PROVIDER_PATH_PREFIX + registrationId + ROLES_ADMIN_PATH_SUFFIX;
    //noinspection unchecked
    return this.env.getProperty(rolesAdminConfig, List.class, new ArrayList<String>());
  }

  private Boolean isAllAdmin(@NotBlank final String registrationId) {
    String allAdminConfig = OPENAEV_PROVIDER_PATH_PREFIX + registrationId + ALL_ADMIN_PATH_SUFFIX;
    return this.env.getProperty(allAdminConfig, Boolean.class, false);
  }
}

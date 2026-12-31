package io.openaev.service.tenants;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.database.specification.UserSpecification.fromIds;
import static io.openaev.database.specification.UserSpecification.inTenant;
import static io.openaev.database.specification.UserSpecification.organizationsInTenant;
import static io.openaev.service.account.PrivilegeEscalationValidator.assertNoneUnheld;
import static io.openaev.service.account.PrivilegeEscalationValidator.getUnheldCapabilities;
import static io.openaev.utils.pagination.CriteriaBuilderPagination.paginate;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;

import io.openaev.api.users.dto.UserInput;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.api.users.dto.UserOutput;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CapabilityScope;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.raw.RawUser;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.specification.UserSpecification;
import io.openaev.multitenancy.DependenciesManager;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exception.TenantMembershipRequiredException;
import io.openaev.rest.exception.TenantWriteScopeException;
import io.openaev.service.PermissionService;
import io.openaev.service.TenantGroupService;
import io.openaev.service.UserCreationScope;
import io.openaev.service.UserService;
import io.openaev.service.account.AccountNotAddableException;
import io.openaev.service.account.ExistingAccountException;
import io.openaev.service.account.PrivilegeEscalationValidator;
import io.openaev.service.account.ReservedKeyValidator;
import io.openaev.service.organization.OrganizationService;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utils.users.UserQueryHelper;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class TenantUserService implements DependenciesManager {

  private final UserService userService;
  private final UserRepository userRepository;
  private final TenantRepository tenantRepository;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final OrganizationService organizationService;
  // Resolved on use, to break the cycle PermissionService -> AutonomousRunService -> FindingService
  // -> FindingRecordingService -> TenantUserService.
  private final ObjectProvider<PermissionService> permissionServiceProvider;
  private final TenantGroupService tenantGroupService;
  @PersistenceContext private EntityManager entityManager;

  // -- CREATE --

  /**
   * Creates a user and attaches it to the tenant of the request's write scope, or attaches an
   * existing user unless asked to reject it. An existing user with no password is sent the password setup e-mail.
   *
   * @param caller the user who asks for the creation
   * @param rejectExisting whether an existing account is refused instead of attached
   * @throws ExistingAccountException when {@code rejectExisting} and the e-mail has an account
   * @throws AccountNotAddableException when the caller may not attach the existing account, see
   *     {@link #assertCallerMayWriteExisting}
   */
  public UserOutput createOrAttach(
      TxCtx ctx, User caller, UserInput input, boolean rejectExisting) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    BaseEvent.attributeRequestEventsTo(tenantId, User.class);
    var existingUser = userRepository.findByEmailIgnoreCase(input.email());
    if (existingUser.isPresent()) {
      lockMembershipOf(existingUser.get());
      // A member is already listed: telling so discloses nothing, whoever the caller is.
      if (rejectExisting && isMember(existingUser.get().getId(), tenantId)) {
        throw new ExistingAccountException(ExistingAccountException.ALREADY_MEMBER);
      }
      // Before the refusals below, which tell about an account outside the tenant.
      assertCallerMayWriteExisting(caller, existingUser.get(), tenantId);
      if (rejectExisting) {
        throw new ExistingAccountException(
            existingUser.get().getType() == input.type()
                ? ExistingAccountException.EXISTS_OUTSIDE_TENANT
                : ExistingAccountException.TYPE_MISMATCH);
      }
      String userId = existingUser.get().getId();
      attachToTenant(userId, tenantId);
      userService.assignAutoAssignGroups(userId, List.of(tenantId));
      // Reload user after @Modifying queries cleared the persistence context
      User reloaded = userRepository.findById(userId).orElseThrow();
      // A person has no password yet. The typed one is never written on an existing account: its
      // owner chooses it through the e-mail.
      if (reloaded.getType() == UserType.STANDARD && !StringUtils.hasText(reloaded.getPassword())) {
        userService.requestPasswordSetup(reloaded.getEmail(), reloaded.getLang());
      }
      return toOutput(reloaded, tenantId);
    }
    User user = userService.createUser(input, UserCreationScope.TENANT);
    applyOrganization(user, input.organizationId(), tenantId);
    attachToTenant(user.getId(), tenantId);
    userService.assignAutoAssignGroups(user.getId(), List.of(tenantId));
    // Reload user after @Modifying queries cleared the persistence context
    User reloaded = userRepository.findById(user.getId()).orElseThrow();
    return toOutput(reloaded, tenantId);
  }

  /**
   * Whether the caller may write, or attach to the tenant, an existing account found by e-mail: a
   * platform administrator caller may; any other caller only for a member of the tenant who is not
   * a platform administrator. For a member, the account is decided as {@link
   * UserService#isPlatformAdministratorForWrite} does, so it runs in the transaction of the write
   * and the locks it takes hold until that transaction ends.
   *
   * @param caller the user who asks, or null when no user is authenticated (an import run by a
   *     job): such a run is not a platform administrator
   */
  public boolean callerMayWriteExisting(
      @Nullable User caller, @NotNull User existing, @NotBlank String tenantId) {
    PermissionService permissionService = permissionServiceProvider.getObject();
    return PrivilegeEscalationValidator.mayWriteExistingAccount(
        () -> userService.isPlatformAdministratorForWrite(existing.getId()),
        () -> isMember(existing.getId(), tenantId),
        () -> caller != null && permissionService.isPlatformAdministrator(caller));
  }

  /**
   * Refuses, before any write, an existing account the caller may not write or attach.
   *
   * @throws AccountNotAddableException see {@link #callerMayWriteExisting}
   */
  public void assertCallerMayWriteExisting(
      @NotNull User caller, @NotNull User existing, @NotBlank String tenantId) {
    if (!callerMayWriteExisting(caller, existing, tenantId)) {
      throw new AccountNotAddableException();
    }
  }

  /**
   * Locks the row of the user until the transaction of the caller ends, then reads the user again
   * into the given entity. The lock is the first one of {@link UserService#lockForWrite}: the
   * writers that read a membership of the user and then attach or detach it take it before that
   * read, so they run one after the other on the same user, and in the order of the writers of its
   * groups and roles, each one on the groups and the profile the other one committed.
   *
   * @param user the user, loaded before the lock and managed by the persistence context of the
   *     caller
   * @throws ElementNotFoundException when the user is deleted while the caller waits for the lock
   */
  public void lockMembershipOf(@NotNull User user) {
    if (!lockMembershipRow(user.getId())) {
      throw new ElementNotFoundException("User not found with id: " + user.getId());
    }
    userService.reloadUser(user);
  }

  /**
   * The lock of {@link #lockMembershipOf}, for a caller that loads the user after it.
   *
   * @return whether the user row exists
   */
  private boolean lockMembershipRow(String userId) {
    return !userRepository.lockRowAgainstNewLinks(userId).isEmpty();
  }

  /**
   * Whether the user is a member of the tenant, read from the database, not from the membership
   * cache: a writer that holds the lock of {@link #lockMembershipOf} reads the membership committed
   * before it. A tenant marked as deleted has no member.
   *
   * @return whether the user is linked to the tenant and the tenant is not marked as deleted
   */
  public boolean isMember(@NotBlank String userId, @NotBlank String tenantId) {
    return tenantRepository.existsByUserIdAndTenantId(userId, tenantId);
  }

  public void attachToTenant(@NotBlank String userId, @NotBlank String tenantId) {
    tenantRepository.addUserToTenant(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, tenantId);
  }

  // -- READ --

  /** Returns a user by ID within the tenant of the request. */
  @Transactional(readOnly = true)
  public UserOutput user(TxCtx ctx, @NotBlank final String userId) {
    String tenantId = readTenant(ctx);
    return userRepository
        .findOne(inTenant(tenantId).and(UserSpecification.byId(userId)))
        .map(user -> toOutput(user, tenantId))
        .orElseThrow(() -> new ElementNotFoundException("User not found with id: " + userId));
  }

  /** Finds users by IDs within the tenant of the request. */
  @Transactional(readOnly = true)
  public List<UserOutput> find(TxCtx ctx, @NotNull final List<String> userIds) {
    if (userIds.isEmpty()) {
      return List.of();
    }
    String tenantId = readTenant(ctx);
    return toOutputs(userRepository.findAll(inTenant(tenantId).and(fromIds(userIds))), tenantId);
  }

  /**
   * The users among these ids that are members of the tenant: an id that is not a member is
   * dropped. Blank ids are ignored and a repeated id counts once.
   */
  @Transactional(readOnly = true)
  public List<User> findMembers(@NotBlank String tenantId, @NotNull List<String> userIds) {
    return findMembersAmong(tenantId, userIds);
  }

  /**
   * Same as {@link #findMembers}, for a caller that needs at least one of the ids it names. A null
   * list names no id.
   *
   * @throws ElementNotFoundException when ids are named and none of them is a member of the tenant
   */
  @Transactional(readOnly = true)
  public List<User> findMembersOrThrow(@NotBlank String tenantId, @Nullable List<String> userIds) {
    List<String> namedIds = userIds == null ? List.of() : userIds;
    List<User> members = findMembersAmong(tenantId, namedIds);
    if (members.isEmpty() && namedIds.stream().anyMatch(StringUtils::hasText)) {
      throw new ElementNotFoundException("No member of this tenant among the user ids");
    }
    return members;
  }

  /** Returns all users belonging to the tenant of the request. */
  @Transactional(readOnly = true)
  public List<RawUser> users(TxCtx ctx) {
    return userRepository.rawAllInTenant(readTenant(ctx));
  }

  // -- SEARCH --

  /** Searches users belonging to the tenant of the request. */
  @Transactional(readOnly = true)
  public Page<UserOutput> search(TxCtx ctx, SearchPaginationInput searchPaginationInput) {
    String tenantId = readTenant(ctx);
    Specification<User> tenantSpec = inTenant(tenantId);
    // After the filters, which may join the organizations of the user (see organizationsInTenant).
    Specification<User> organizationsOfTenant = organizationsInTenant(tenantId);
    var cb = entityManager.getCriteriaBuilder();
    return buildPaginationCriteriaBuilder(
        (spec, specCount, pageable) ->
            paginate(
                entityManager,
                User.class,
                tenantSpec.and(spec).and(organizationsOfTenant),
                tenantSpec.and(specCount).and(organizationsOfTenant),
                pageable,
                (cq, root) -> UserQueryHelper.select(cb, cq, root, tenantId),
                UserQueryHelper::execution),
        searchPaginationInput,
        User.class);
  }

  // -- UPDATE --

  /**
   * Updates profile fields of a user within the tenant of the request's write scope. Does NOT
   * modify tenant memberships or admin status: those are platform-level operations.
   *
   * @param caller the user who asks for the update
   */
  public UserOutput update(TxCtx ctx, User caller, @NotBlank String userId, UserInput input) {
    ReservedKeyValidator.validateUserEmailPattern(input.email());
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    BaseEvent.attributeRequestEventsTo(tenantId, User.class);
    Specification<User> spec = inTenant(tenantId).and(UserSpecification.byId(userId));
    User existing =
        userRepository
            .findOne(spec)
            .orElseThrow(() -> new ElementNotFoundException("User not found with id: " + userId));
    ReservedKeyValidator.validateUserEmailPattern(existing.getEmail());
    userService.assertMayWrite(caller, userId);
    PrivilegeEscalationValidator.assertAdminFlagUnchanged(input.admin(), existing.isAdmin());
    userService.applyProfile(existing, input);
    applyOrganization(existing, input.organizationId(), tenantId);
    return toOutput(userRepository.save(existing), tenantId);
  }

  /**
   * Sets the organization the user holds in the given tenant, leaving the ones it holds in other
   * tenants untouched. An empty value clears that tenant's organization; an unknown organization,
   * or one of another tenant, is rejected rather than cleared.
   */
  private void applyOrganization(User user, String organizationId, String tenantId) {
    Organization organization = null;
    if (StringUtils.hasText(organizationId)) {
      organization = organizationService.findById(organizationId);
      if (!tenantId.equals(organization.getTenant().getId())) {
        throw new ElementNotFoundException("Organization not found: " + organizationId);
      }
    }
    userRepository.assignOrganization(user, tenantId, organization);
  }

  // -- OUTPUT --

  // Only the request's tenant's organization is exposed: a user may belong to another tenant's.
  private UserOutput toOutput(User user, String tenantId) {
    return toOutputs(List.of(user), tenantId).getFirst();
  }

  private List<UserOutput> toOutputs(List<User> users, String tenantId) {
    Map<String, Organization> organizations =
        organizationService.usersOrganizationsInTenant(users, tenantId);
    return users.stream().map(user -> UserMapper.toOutput(user, tenantId, organizations)).toList();
  }

  // -- DELETE --

  /**
   * What one request reads once: the capabilities each group of the tenant asks for, and the rights
   * of the caller. A request creates one and passes it to every check it makes, on its own thread.
   */
  public static final class DetachScope {
    private final Map<String, Set<Capability>> requiredByGroup = new HashMap<>();
    private User caller;
  }

  /**
   * Detaches a user from the tenant of the request's write scope without deleting the user, after
   * checking that the caller may.
   *
   * @param caller the user who asks for the detach
   */
  public void detach(TxCtx ctx, User caller, String userId) {
    detach(ctx, caller, userId, new DetachScope());
  }

  /**
   * Same as {@link #detach(TxCtx, User, String)}, with the reads of {@code scope} shared by the
   * other checks of the request.
   *
   * @param caller the user who asks for the detach
   */
  public void detach(TxCtx ctx, User caller, String userId, DetachScope scope) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    // Before the load and the checks; the load answers an id with no row as unknown.
    lockMembershipRow(userId);
    User user = userService.user(userId);
    // The caller is loaded before the lock: reload it so its groups are the committed ones.
    if (userId.equals(caller.getId())) {
      userService.reloadUser(user);
    }
    assertCanDetach(ctx, caller, userId, scope);
    ReservedKeyValidator.validateUserEmailPattern(user.getEmail());
    // Before the membership row goes away, so the groups it granted go with it.
    userService.revokeTenantGroups(userId, List.of(tenantId));
    userService.removeTenantPlayerLinks(userId, List.of(tenantId));
    tenantRepository.removeUserFromTenant(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, tenantId);
  }

  /**
   * The groups the user leaves are the groups of the tenant: the caller holds the capabilities of
   * their roles in that tenant, or is an administrator or holds the all-rights capability on the
   * platform or in the tenant. The platform-wide holder is let through here, which is wider than
   * the group members route, where the rights are read in the tenant. Callers run it before the
   * first write of a removal, so a refused request has written nothing.
   *
   * <p>The capabilities a group asks for and the rights of the caller are read once into {@code
   * scope}, which the caller owns for the length of one request; the groups of the user are read at
   * each call.
   *
   * <p>The rule of {@link UserService#assertMayWrite} on a member of the tenant comes first.
   *
   * @param caller the user who asks for the detach
   * @throws ForbiddenException when the user is a platform administrator and the caller is not
   * @throws io.openaev.rest.exception.PrivilegeGrantException when a group asks for a capability
   *     the caller does not hold
   */
  public void assertCanDetach(TxCtx ctx, User caller, String userId, DetachScope scope) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    // A user who is not a member of the write tenant has nothing to detach: the answer is the same
    // for every target.
    if (tenantRepository.existsByUserIdAndTenantId(userId, tenantId)) {
      userService.assertMayWrite(caller, userId);
    }
    assertHoldsCapabilitiesOfGroups(ctx, caller, userId, scope);
  }

  /**
   * The capability rule of {@link #assertCanDetach} alone, for a caller whose query has left out
   * the platform administrators: the rule of {@link UserService#assertMayWrite} holds for every
   * user it asks about.
   *
   * @param caller the user who asks for the detach
   * @throws io.openaev.rest.exception.PrivilegeGrantException when a group asks for a capability
   *     the caller does not hold
   */
  public void assertHoldsCapabilitiesOfGroups(
      TxCtx ctx, User caller, String userId, DetachScope scope) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    assertNoneUnheld(
        getUnheldCapabilitiesOfGroups(tenantId, caller, userId, scope), CapabilityScope.TENANT);
  }

  /**
   * The capability rule of {@link #assertCanDetach}, answered as a boolean. A select-all skips the
   * platform administrators before it asks.
   *
   * @param caller the user who asks for the detach
   */
  public boolean isDetachAllowed(TxCtx ctx, User caller, String userId, DetachScope scope) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return getUnheldCapabilitiesOfGroups(tenantId, caller, userId, scope).isEmpty();
  }

  /** The capabilities of the first group of the user in the tenant the caller does not hold. */
  private Set<Capability> getUnheldCapabilitiesOfGroups(
      String tenantId, User caller, String userId, DetachScope scope) {
    List<Set<Capability>> required = getRequiredCapabilitiesOfGroups(tenantId, userId, scope);
    if (required.isEmpty()) {
      return Set.of();
    }
    User callerRights = resolveCallerRights(caller, tenantId, scope);
    // The holder of the all-rights capability on the platform detaches from every group.
    if (callerRights.hasPlatformBypass()) {
      return Set.of();
    }
    return required.stream()
        .map(
            capabilities ->
                getUnheldCapabilities(callerRights, capabilities, CapabilityScope.TENANT))
        .filter(unheld -> !unheld.isEmpty())
        .findFirst()
        .orElse(Set.of());
  }

  private List<Set<Capability>> getRequiredCapabilitiesOfGroups(
      String tenantId, String userId, DetachScope scope) {
    return userService.user(userId).getUnscopedGroups().stream()
        .filter(group -> group.getTenant() != null && tenantId.equals(group.getTenant().getId()))
        .map(
            group ->
                scope.requiredByGroup.computeIfAbsent(
                    group.getId(), id -> tenantGroupService.getCapabilitiesOfRoles(group)))
        .toList();
  }

  private User resolveCallerRights(User caller, String tenantId, DetachScope scope) {
    if (scope.caller == null) {
      scope.caller = permissionServiceProvider.getObject().rightsIn(caller, tenantId);
    }
    return scope.caller;
  }

  // -- DEPENDENCIES MANAGER --

  @Override
  public void createDependencyForTenant(Tenant tenant) {
    attachToTenant(currentUser().getId(), tenant.getId());
  }

  @Override
  public void deleteDependencyForTenant(String tenantId) {
    // users_tenants rows are cascade-deleted via FK on tenants table
    for (String userId : userRepository.findUserIdsByTenantId(tenantId)) {
      tenantMembershipCacheManager.evict(userId, tenantId);
    }
  }

  // -- INTERNAL --

  // Shared by the two @Transactional entry points: an intra-class call skips the Spring proxy.
  private List<User> findMembersAmong(String tenantId, List<String> userIds) {
    List<String> distinctIds = userIds.stream().filter(StringUtils::hasText).distinct().toList();
    if (distinctIds.isEmpty()) {
      return List.of();
    }
    return userRepository.findAllByIdInAndTenantId(distinctIds, tenantId);
  }

  /**
   * The tenant a read answers for: the one the request's scope pins. A scope of several tenants has
   * no single answer, and a scope of none (a caller with no membership on the non-prefixed route)
   * reads no tenant: both are refused.
   */
  private String readTenant(TxCtx ctx) {
    Set<String> scoped = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (scoped.isEmpty()) {
      throw new TenantMembershipRequiredException();
    }
    if (scoped.size() != 1) {
      throw new TenantWriteScopeException(
          "A read of users needs a single-tenant scope; the request scope holds "
              + scoped.size()
              + " tenants. Provide an explicit tenant selector.");
    }
    return scoped.iterator().next();
  }
}

package io.openaev.service;

import static io.openaev.database.model.User.ROLE_ADMIN;
import static io.openaev.database.model.User.ROLE_USER;
import static io.openaev.utils.pagination.CriteriaBuilderPagination.paginate;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static java.time.Instant.now;

import io.openaev.aop.audit_log.AuditEvent;
import io.openaev.aop.audit_log.AuditEventOrigin;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.api.users.dto.UserInput;
import io.openaev.api.users.dto.UserOutput;
import io.openaev.config.*;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawNewsFeedRecipient;
import io.openaev.database.raw.RawUserIdentity;
import io.openaev.database.repository.*;
import io.openaev.database.specification.GroupSpecification;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.rest.user.form.user.ChangePasswordInput;
import io.openaev.service.account.PrivilegeEscalationValidator;
import io.openaev.service.account.ReservedKeyValidator;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.service.user_events.UserPasswordSetupRequestedEvent;
import io.openaev.utils.RandomUtils;
import io.openaev.utils.ReferenceResolver;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utils.users.UserQueryHelper;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.collections4.map.PassiveExpiringMap;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * Service for managing user accounts and authentication.
 *
 * <p>Provides methods for user CRUD operations, password management, token handling, and session
 * management. Admin users are cached for performance optimization.
 *
 * @see io.openaev.database.model.User
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {

  /**
   * A query that takes a list of user ids takes at most this many: one bind parameter per id, and
   * the PostgreSQL driver accepts at most 65,535 parameters per statement.
   */
  public static final int USER_IDS_PER_QUERY = 10_000;

  private record EmailChangeRequest(String confirmationCode, String newEmail) {}

  private static final long tenMinutes = 1000L * 60L * 10L;
  private static final long TOKEN_VALIDITY_MINUTES = Math.ceilDivExact(tenMinutes, 60000);

  /**
   * App root: logged out, the login screen opens the password setup form on the code it carries.
   */
  private static final String PASSWORD_SETUP_URI = "/?code=";

  private final Map<String, String> resetTokenMap = new PassiveExpiringMap<>(tenMinutes);
  private final Map<String, EmailChangeRequest> emailChangeConfirmationTokenMap =
      new PassiveExpiringMap<>(tenMinutes);

  /** Password encoder using Argon2 algorithm (Spring Security 5.8 defaults). */
  private final Argon2PasswordEncoder passwordEncoder =
      Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();

  @Resource private SessionManager sessionManager;
  @PersistenceContext private EntityManager entityManager;

  private final UserRepository userRepository;
  private final TagRepository tagRepository;
  private final GroupRepository groupRepository;
  private final UserGroupMembershipService userGroupMembershipService;
  private final TokenRepository tokenRepository;
  private final TenantRepository tenantRepository;
  private final ReferenceResolver referenceResolver;
  private final CacheManager cacheManager;
  private MailingService mailingService;
  private final RandomUtils randomUtils;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final MarkingClearanceCacheManager markingClearanceCacheManager;
  private final TenantScopedTransaction tenantTx;
  private final TenantScopeResolver tenantScopeResolver;
  private final ApplicationEventPublisher eventPublisher;
  private final ObjectProvider<AuditLogger> auditLoggerProvider;
  // Resolved on use, to break the cycle PermissionService -> InjectService -> UserService.
  private final ObjectProvider<PermissionService> permissionServiceProvider;
  // Resolved on use: PlatformGroupService depends on this service.
  private final ObjectProvider<PlatformGroupService> platformGroupServiceProvider;
  private final OpenAEVConfig openAEVConfig;
  private final PlatformEmailLayout platformEmailLayout;

  /** Cache for admin users to improve lookup performance. */
  private Cache adminCache;

  // -- COUNT --

  @Autowired
  public void setMailingService(@Lazy MailingService mailingService) {
    this.mailingService = mailingService;
  }

  /**
   * Returns the total count of users in the system.
   *
   * @return the number of users
   */
  public long globalCount() {
    return userRepository.globalCount();
  }

  /**
   * Returns the platform users of the given tenants (players and reserved accounts excluded), with
   * the XTM Hub news feed types they unsubscribed from.
   */
  public List<RawNewsFeedRecipient> newsFeedRecipients(Collection<String> tenantIds) {
    return userRepository.rawNewsFeedRecipients(tenantIds);
  }

  /**
   * Returns the ids of the users who belong to at least one of the given tenants, none for an empty
   * set of tenants. Unlike {@code TenantUserService#users}, which answers for the one tenant a
   * request pins, it answers for a scope of any size.
   */
  @Transactional(readOnly = true)
  public List<String> findUserIdsInTenants(Collection<String> tenantIds) {
    return tenantIds.isEmpty() ? List.of() : userRepository.findUserIdsByTenantIdIn(tenantIds);
  }

  /**
   * Returns the id, email and names of the given users, one query per list of {@link
   * #USER_IDS_PER_QUERY} ids, none for an empty list.
   */
  @Transactional(readOnly = true)
  public List<RawUserIdentity> findUserIdentities(List<String> userIds) {
    return ListUtils.partition(userIds, USER_IDS_PER_QUERY).stream()
        .flatMap(ids -> userRepository.rawIdentities(ids).stream())
        .toList();
  }

  /**
   * Returns the XTM Hub news feed types the user unsubscribed from. Read from the database rather
   * than from {@link #currentUser()}, whose admin cache is not refreshed by an update.
   */
  @Transactional(readOnly = true)
  public String[] findNewsFeedUnsubscribedTypes(@NotBlank final String userId) {
    return userRepository
        .findById(userId)
        .orElseThrow(() -> new ElementNotFoundException("User not found"))
        .getUnsubscribedNewsFeedTypes();
  }

  // -- CREATE --

  /**
   * Creates a user. The {@link UserCreationScope} decides which auto-assign groups are granted, and
   * whether the tenants carried by the input are honoured.
   */
  @Transactional(rollbackFor = Exception.class)
  public User createUser(UserInput input, UserCreationScope scope) {
    return applyCreate(input, scope);
  }

  /**
   * Creates a platform user from a request whose scope is {@code ctx}. The roles of the groups
   * auto-assigned from the input's tenants are read in that scope, so the event of the creation is
   * attributed to a tenant of it, the default one when it is of the scope: a consumer of a tenant
   * outside the scope is not sent fields derived from roles that were not read for it.
   */
  @Transactional(rollbackFor = Exception.class)
  public User createUser(TxCtx ctx, UserInput input, UserCreationScope scope) {
    BaseEvent.attributeRequestEventsToOneOf(TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx), User.class);
    return applyCreate(input, scope);
  }

  private User applyCreate(UserInput input, UserCreationScope scope) {
    ReservedKeyValidator.validateUserEmailPattern(input.email());
    if (userRepository.findByEmailIgnoreCase(input.email()).isPresent()) {
      throw new DataIntegrityViolationException(
          "User with email " + input.email() + " already exists");
    }
    PrivilegeEscalationValidator.assertAdminFlagUnchanged(input.admin(), false);
    // A tenant creator has no authority over other tenants: it never attaches any, the caller
    // attaches its own right after.
    List<String> tenantIds = scope == UserCreationScope.PLATFORM ? input.tenantIds() : List.of();
    User user = new User();
    user.setUpdateAttributes(input);
    user.setTags(referenceResolver.resolve(input.tagIds(), Tag.class, tagRepository::countByIdIn));
    user.setTenants(
        new ArrayList<>(
            referenceResolver.resolve(tenantIds, Tenant.class, tenantRepository::countByIdIn)));
    String password = input.plainPassword();
    User createdUser;
    // Scope widened to the attached tenants for their auto-assign groups, then restored.
    try (TenantScopedTransaction.CapturedScope callerScope =
        tenantTx.captureScopeOfCurrentTransaction()) {
      if (!CollectionUtils.isEmpty(tenantIds)) {
        tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenants(tenantIds));
      }
      createdUser = createUser(user, password, UUID.randomUUID().toString(), scope);
    }
    // A tenant creator sets the organization itself, once it knows its tenant.
    if (scope == UserCreationScope.PLATFORM) {
      applyPlatformOrganization(createdUser, input.organizationId());
    }
    if (!CollectionUtils.isEmpty(tenantIds)) {
      tenantMembershipCacheManager.evictForUser(createdUser.getId(), tenantIds);
    }
    if (!StringUtils.hasText(password)) {
      requestAccountActivation(createdUser.getEmail(), createdUser.getLang());
    }
    return createdUser;
  }

  /**
   * Creates a user for internal/technical purposes (SSO login, connector provisioning, service
   * accounts). Such a user always lands in a tenant, attached by the caller right after: the
   * platform auto-assign groups are therefore never granted. Callers own the group assignment —
   * either explicitly (technical accounts) or through {@link #assignAutoAssignGroups(String,
   * Collection)} once the tenant is attached (SSO).
   */
  @Transactional(rollbackFor = Exception.class)
  public User createInternalUser(String email, String firstname, String lastname, String token) {
    if (userRepository.findByEmailIgnoreCase(email).isPresent()) {
      throw new DataIntegrityViolationException("User with email " + email + " already exists");
    }
    User user = new User();
    user.setEmail(email);
    user.setFirstname(firstname);
    user.setLastname(lastname);
    return createUser(user, null, token, UserCreationScope.TENANT);
  }

  private User createUser(User user, String password, String token, UserCreationScope scope) {
    if (StringUtils.hasLength(password)) {
      user.setPassword(this.encodeUserPassword(password));
    }
    // Creation enters every scope at once: the platform when created from the platform screen,
    // plus each tenant attached in the input. The user is new, so its groups are complete in memory
    // and the event of its creation carries them: they are set before the first save, as one
    // insert per row, where a user that already exists is granted row by row.
    grantAutoAssignGroupsToNewUser(
        user,
        user.getTenants().stream().map(Tenant::getId).toList(),
        scope == UserCreationScope.PLATFORM);
    User savedUser = userRepository.save(user);
    this.createUserToken(savedUser, token);
    return savedUser;
  }

  // -- READ --

  /**
   * Returns a user by ID (platform scope, no tenant filtering).
   *
   * <p>No {@code @Transactional} here: {@code userRepository.findById(...)} already runs under its
   * own Spring Data JPA transaction.
   *
   * <p>The roles of the user's groups are not read under the user's tenant memberships: a caller
   * that evaluates the user's capabilities loads it through {@link #userWithRoles(String)}, as
   * {@link #currentUser()} does.
   */
  public User user(@NotBlank final String userId) {
    return userRepository
        .findById(userId)
        .orElseThrow(() -> new ElementNotFoundException("User not found with id: " + userId));
  }

  /** Finds users by IDs (platform scope, no tenant filtering). */
  @Transactional(readOnly = true)
  public List<User> find(@NotNull final List<String> userIds) {
    if (userIds.isEmpty()) {
      return List.of();
    }
    return userRepository.findAllById(userIds);
  }

  // -- SEARCH --

  /** Searches users with pagination (platform scope, no tenant filtering). */
  @Transactional(readOnly = true)
  public Page<UserOutput> search(SearchPaginationInput searchPaginationInput) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    return buildPaginationCriteriaBuilder(
        (spec, specCount, pageable) ->
            paginate(
                entityManager,
                User.class,
                spec,
                specCount,
                pageable,
                (cq, root) -> UserQueryHelper.selectForPlatform(cb, cq, root),
                UserQueryHelper::executionWithTenants),
        searchPaginationInput,
        User.class);
  }

  // -- UPDATE --

  /**
   * Updates a user without declaring the tenants of its event: the event takes the tenant the
   * transaction pins, if any.
   *
   * @param caller the user who asks for the update
   * @throws ForbiddenException when the user is a platform administrator and the caller is not
   */
  @Transactional(rollbackFor = Exception.class)
  public User updateUser(User caller, String userId, UserInput input) {
    return applyUpdate(caller, userId, input);
  }

  /**
   * Updates a user from a request whose scope is {@code ctx}. The roles of the user's groups are
   * read in that scope, so the event of the update is attributed to a tenant of it, the default one
   * when it is of the scope: a consumer of a tenant outside the scope is not sent fields derived
   * from roles that were not read for it.
   *
   * @param caller the user who asks for the update
   * @throws ForbiddenException when the user is a platform administrator and the caller is not
   */
  @Transactional(rollbackFor = Exception.class)
  public User updateUser(TxCtx ctx, User caller, String userId, UserInput input) {
    BaseEvent.attributeRequestEventsToOneOf(TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx), User.class);
    return applyUpdate(caller, userId, input);
  }

  private User applyUpdate(User caller, String userId, UserInput input) {
    // Check if new email is reserved
    ReservedKeyValidator.validateUserEmailPattern(input.email());
    // Group reads and writes cover the user's current and attached tenants, whatever the
    // operator's own memberships (as the SSO login); set around each use, then restored.
    Set<String> groupScopeTenantIds =
        new LinkedHashSet<>(userRepository.findTenantIdsByUserId(userId));
    if (input.tenantIds() != null) {
      groupScopeTenantIds.addAll(input.tenantIds());
    }
    User existing;
    try (TenantScopedTransaction.CapturedScope callerScope =
        tenantTx.captureScopeOfCurrentTransaction()) {
      if (!groupScopeTenantIds.isEmpty()) {
        tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenants(groupScopeTenantIds));
      }
      existing = user(userId);
    }
    // Check if previous email is reserved
    ReservedKeyValidator.validateUserEmailPattern(existing.getEmail());
    assertMayWrite(caller, userId);
    // Capture old tenant IDs before update for cache eviction
    List<String> oldTenantIds =
        existing.getTenants() != null
            ? existing.getTenants().stream().map(Tenant::getId).toList()
            : List.of();
    PrivilegeEscalationValidator.assertAdminFlagUnchanged(input.admin(), existing.isAdmin());
    applyProfile(existing, input);
    applyPlatformOrganization(existing, input.organizationId());
    existing.setTenants(
        new ArrayList<>(
            referenceResolver.resolve(
                input.tenantIds(), Tenant.class, tenantRepository::countByIdIn)));
    // Only tenants the user just joined trigger auto-assignment: re-applying it to tenants he
    // already belonged to would restore groups deliberately removed from within those tenants.
    List<String> currentTenantIds = existing.getTenants().stream().map(Tenant::getId).toList();
    List<String> attachedTenantIds =
        currentTenantIds.stream().filter(tenantId -> !oldTenantIds.contains(tenantId)).toList();
    // Symmetrically, a membership must not outlive the tenant attachment that granted it.
    List<String> detachedTenantIds =
        oldTenantIds.stream().filter(tenantId -> !currentTenantIds.contains(tenantId)).toList();
    try (TenantScopedTransaction.CapturedScope callerScope =
        tenantTx.captureScopeOfCurrentTransaction()) {
      if (!groupScopeTenantIds.isEmpty()) {
        tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenants(groupScopeTenantIds));
      }
      // Reloaded under the wider scope: the tag replacement reloaded its groups under the narrow
      // one.
      entityManager.refresh(existing);
      assignAutoAssignGroups(existing, attachedTenantIds, false);
      revokeTenantGroups(existing, detachedTenantIds);
      removeTenantPlayerLinks(userId, detachedTenantIds);
      // Both write the membership rows in SQL and leave the loaded groups as they were before:
      // reloaded, so the update event carries the groups the user holds now.
      if (!attachedTenantIds.isEmpty() || !detachedTenantIds.isEmpty()) {
        entityManager.refresh(existing);
      }
    }
    // The refresh left the streamed associations lazy again; load them in the caller's scope.
    loadStreamedAssociations(existing);
    User savedUser = userRepository.save(existing);
    // Evict cache for old tenants (removed memberships) and new tenants (added memberships)
    List<String> newTenantIds = input.tenantIds() != null ? input.tenantIds() : List.of();
    List<String> allAffectedTenants = new ArrayList<>(oldTenantIds);
    allAffectedTenants.addAll(newTenantIds);
    tenantMembershipCacheManager.evictForUser(userId, allAffectedTenants);
    // Group membership just changed (attach/detach), which can shrink the user's marking
    // clearance; the cache is keyed by user and does not know about this write on its own.
    if (!attachedTenantIds.isEmpty() || !detachedTenantIds.isEmpty()) {
      markingClearanceCacheManager.evictForUser(userId);
    }
    sessionManager.refreshUserSessions(savedUser);
    return savedUser;
  }

  /**
   * Checks, in the transaction of a write of the user and before it, that the caller may write it:
   * writing a platform administrator takes a platform administrator, as {@link
   * #isPlatformAdministratorForWrite} decides it.
   *
   * @param caller the user who asks for the write
   * @param userId the user the write changes
   * @throws ForbiddenException when the user is a platform administrator and the caller is not
   */
  public void assertMayWrite(@NotNull final User caller, @NotBlank final String userId) {
    permissionServiceProvider
        .getObject()
        .assertMayWriteUser(caller, isPlatformAdministratorForWrite(userId));
  }

  /**
   * Whether the user is a platform administrator, decided in the transaction of a write that
   * depends on it, on the state the database holds once the locks of {@link #lockForWrite} are
   * taken. They hold until the transaction ends, so a membership, a link or a capability that makes
   * the user a platform administrator is written either before the decision, which reads it, or
   * after the write.
   *
   * @param userId the user the write changes
   */
  public boolean isPlatformAdministratorForWrite(@NotBlank final String userId) {
    Set<Capability> platformCapabilities = lockForWrite(List.of(userId));
    return permissionServiceProvider
        .getObject()
        .isPlatformAdministratorOnState(
            userRepository.existsByIdAndAdminTrue(userId), platformCapabilities);
  }

  /**
   * Locks, until the transaction ends, the rows of the users, then of the platform groups they are
   * members of, then of the platform roles those groups link, each set in ascending id order, as
   * the writers of those groups and roles lock them. A transaction that writes several users takes
   * them all here before its first check, so it never waits for the row of a user while it holds a
   * group or a role.
   *
   * @return the capabilities those roles hold in the database
   */
  public Set<Capability> lockForWrite(@NotNull final Collection<String> userIds) {
    // Against new links: the insert of a membership row waits for this lock, not for lockRow.
    userRepository.lockRowsAgainstNewLinks(userIds);
    return platformGroupServiceProvider.getObject().lockPlatformGroupsOfMembers(userIds);
  }

  public void applyProfile(User user, UserInput input) {
    user.setFirstname(input.firstname());
    user.setLastname(input.lastname());
    user.setPhone(input.phone());
    user.setPhone2(input.phone2());
    user.setPgpKey(input.pgpKey());
    replaceTags(
        user, referenceResolver.resolve(input.tagIds(), Tag.class, tagRepository::countByIdIn));
  }

  /**
   * Makes the tags of a saved user the given ones among the ones the transaction's scope sees. A
   * user is platform-level and its tags may belong to several tenants, so the links to the tags out
   * of scope are left alone: the ones to drop are deleted and the missing ones inserted, each in
   * one statement, where replacing the collection would delete every row of the user as soon as it
   * is empty. A caller whose scope does not cover every tenant therefore keeps the links to the
   * tags of the tenants it does not see, on the platform route too. The row of the user is locked
   * first and the links it holds are read once the lock is held, never from the collection loaded
   * earlier in the request: two concurrent replacements would otherwise both compute their
   * differences from the same set and leave the union of what they asked for. The changes the
   * caller made to the user are written, and the user is reloaded in every case, the one where the
   * links already are the wanted ones included, so that it answers with the links the database
   * holds after the lock.
   *
   * @param user the saved user
   * @param wanted the tags the user must hold among the ones in scope
   */
  public void replaceTags(User user, Set<Tag> wanted) {
    Set<String> wantedIds = wanted.stream().map(Tag::getId).collect(Collectors.toSet());
    userRepository.lockRow(user.getId());
    Set<String> heldIds = new HashSet<>(userRepository.tagIdsInScope(user.getId()));
    Set<String> toRemove = new HashSet<>(heldIds);
    toRemove.removeAll(wantedIds);
    Set<String> toAdd = new HashSet<>(wantedIds);
    toAdd.removeAll(heldIds);
    if (!toRemove.isEmpty() || !toAdd.isEmpty()) {
      // The join table is written in SQL, so the user row would stay untouched and no update event
      // would reach the connected clients: marking the user updated makes Hibernate publish it.
      user.setUpdatedAt(Instant.now());
      if (!toRemove.isEmpty()) {
        userRepository.removeTags(user.getId(), toRemove);
      }
      if (!toAdd.isEmpty()) {
        userRepository.addTags(user.getId(), toAdd);
      }
    }
    // Written before the reload: a refresh drops what the user holds in memory and unflushed.
    entityManager.flush();
    entityManager.refresh(user);
    loadStreamedAssociations(user);
  }

  /**
   * Loads the associations the activity stream serializes from the user. The update event holds
   * this very instance and the stream reads it after the session is closed, so a collection the
   * refresh leaves unloaded fails there and drops the update for every consumer.
   */
  private void loadStreamedAssociations(User user) {
    Hibernate.initialize(user.getTeams());
    Hibernate.initialize(user.getTags());
    Hibernate.initialize(user.getCommunications());
    Hibernate.initialize(user.getExerciseTeamUsers());
    user.loadOrganizations();
  }

  /**
   * Links the user to an organization from the platform level, in the tenant that organization
   * belongs to: organizations are tenant-level, so a user keeps the ones it holds in other tenants.
   * An empty value changes nothing, since the platform level has no tenant whose organization it
   * could clear.
   */
  private void applyPlatformOrganization(User user, String organizationId) {
    Organization organization = referenceResolver.resolve(organizationId, Organization.class);
    if (organization != null) {
      userRepository.assignOrganization(user, organization.getTenant().getId(), organization);
    }
  }

  /**
   * Writes the pending changes of a managed user, then reloads it from the database. For a caller
   * that wrote the user's membership rows in SQL: the groups loaded before those writes are left as
   * they were, and the event of the user's next change would carry them.
   */
  @Transactional(rollbackFor = Exception.class)
  public void reloadUser(User user) {
    entityManager.flush();
    entityManager.refresh(user);
  }

  /**
   * Saves a user entity directly. For internal/technical use only (SSO provisioning, connector
   * management, group mapping).
   */
  @Transactional(rollbackFor = Exception.class)
  public User saveUser(User user) {
    User savedUser = userRepository.save(user);
    sessionManager.refreshUserSessions(savedUser);
    return savedUser;
  }

  /** Replaces the XTM Hub news feed types the user unsubscribed from. */
  @Transactional(rollbackFor = Exception.class)
  public void updateNewsFeedUnsubscribedTypes(
      @NotBlank final String userId, @NotNull final String[] unsubscribedTypes) {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new ElementNotFoundException("User not found"));
    user.setUnsubscribedNewsFeedTypes(unsubscribedTypes);
    userRepository.save(user);
  }

  /** Resolves an organization reference from its ID (or null if blank). */
  public Organization resolveOrganization(String organizationId) {
    return referenceResolver.resolve(organizationId, Organization.class);
  }

  /** Resolves tag references from their IDs. */
  public java.util.Set<Tag> resolveTags(List<String> tagIds) {
    return referenceResolver.resolve(tagIds, Tag.class, tagRepository::countByIdIn);
  }

  // -- DELETE --

  /**
   * Deletes the account of a user on a request.
   *
   * @param caller the user who asks for the deletion
   * @throws ForbiddenException when the user is a platform administrator and the caller is not
   */
  @Transactional(rollbackFor = Exception.class)
  public void delete(User caller, String userId) {
    User existing = user(userId);
    assertMayWrite(caller, userId);
    deleteAccount(existing);
  }

  /**
   * Deletes the account of a user with no check of a caller: for a system job that acts for no
   * user, and for the players deletion, which refuses every platform administrator before it gets
   * here. Any other request deletes through {@link #delete(User, String)}.
   */
  @Transactional(rollbackFor = Exception.class)
  public void delete(String userId) {
    deleteAccount(user(userId));
  }

  private void deleteAccount(User existing) {
    String userId = existing.getId();
    ReservedKeyValidator.validateUserEmailPattern(existing.getEmail());
    List<String> tenantIds = userRepository.findTenantIdsByUserId(userId);
    sessionManager.invalidateUserSession(userId);
    userRepository.deleteByIdNative(userId);
    tenantMembershipCacheManager.evictForUser(userId, tenantIds);
  }

  // -- AUTH --

  /** Publishes a password reset request so the email is sent asynchronously after commit. */
  public void requestPasswordSetup(String login, String lang) {
    eventPublisher.publishEvent(new UserPasswordSetupRequestedEvent(login, lang, false));
  }

  /**
   * Publishes the activation request of an account created without a password, so its owner is
   * invited to choose one after commit.
   */
  public void requestAccountActivation(String email, String lang) {
    eventPublisher.publishEvent(new UserPasswordSetupRequestedEvent(email, lang, true));
  }

  /**
   * Handles password setup/reset requests after commit by generating a token and sending the
   * localized email asynchronously.
   *
   * @param event event carrying the login email and requested language
   */
  @Async
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
  public void onUserPasswordSetupRequested(UserPasswordSetupRequestedEvent event) {
    sendPasswordSetupEmail(event.email(), event.lang(), event.newAccount());
  }

  private void sendPasswordSetupEmail(String login, String lang, boolean newAccount) {
    Optional<User> optionalUser = userRepository.findByEmailIgnoreCase(login);
    // always compute a random value to reduce gap in time
    // spent between user found and user not found branches
    // note: we still spend more time in the "user found" branch
    // due to sending an email
    String resetToken = randomUtils.getRandomAlphanumeric(64);
    if (optionalUser.isPresent()) {
      User user = optionalUser.get();
      String username = user.getName() != null ? user.getName() : user.getEmail();
      SetupEmailWording wording = setupEmailWording(newAccount, "fr".equals(lang));
      String subject = wording.subject();
      String escapedUsername = escapeForEmailBody(username);
      // Background @Async path (no ambient transaction, no v2 scope): sendEmail resolves the
      // tenant-scoped injectors table for the email notifier, and this reset flow is anonymous/
      // global (login only, no tenant selector), so it always uses the platform default tenant's
      // email integration, matching MailingService's own 3-arg overload default, and its theme.
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () ->
              mailingService.sendEmail(
                  subject, setupEmailBody(escapedUsername, resetToken, wording), List.of(user)));
      // Store in memory reset token
      synchronized (resetTokenMap) {
        resetTokenMap.put(user.getId(), resetToken);
      }
    }
  }

  private record SetupEmailWording(
      String subject,
      String greeting,
      String intro,
      String action,
      String linkHint,
      String codeOnlyHint,
      String validity,
      String closing) {}

  private static SetupEmailWording setupEmailWording(boolean newAccount, boolean french) {
    if (french) {
      return new SetupEmailWording(
          newAccount
              ? "Bienvenue sur OpenAEV : activez votre compte"
              : "Réinitialisation de votre mot de passe OpenAEV",
          "Bonjour %s,",
          newAccount
              ? "Un compte OpenAEV vient d'être créé pour vous. Choisissez votre mot de passe pour l'activer."
              : "Nous avons reçu une demande de réinitialisation de votre mot de passe OpenAEV.",
          newAccount ? "Activer mon compte" : "Choisir un nouveau mot de passe",
          "Si le bouton ne fonctionne pas, ouvrez la page « Mot de passe oublié » d'OpenAEV et saisissez ce code :",
          "Ouvrez la page « Mot de passe oublié » d'OpenAEV et saisissez ce code :",
          "Ce code est valable %s minutes. Passé ce délai, demandez-en un nouveau depuis la page « Mot de passe oublié ».",
          newAccount
              ? "Si vous ne vous attendiez pas à ce message, vous pouvez l'ignorer."
              : "Si vous n'êtes pas à l'origine de cette demande, ignorez ce message : votre mot de passe reste inchangé.");
    }
    return new SetupEmailWording(
        newAccount ? "Welcome to OpenAEV: activate your account" : "Reset your OpenAEV password",
        "Hi %s,",
        newAccount
            ? "An OpenAEV account has just been created for you. Choose your password to activate it."
            : "A request has been made to reset your OpenAEV password.",
        newAccount ? "Activate my account" : "Choose a new password",
        "If the button does not work, open the OpenAEV \"Forgot password\" page and enter this code:",
        "Open the OpenAEV \"Forgot password\" page and enter this code:",
        "This code is valid for %s minutes. After that, request a new one from the \"Forgot password\" page.",
        newAccount
            ? "If you were not expecting this message, you can ignore it."
            : "If you did not ask for this, you can ignore this message: your password stays unchanged.");
  }

  /**
   * The code stays in the body even when the link is there: a client that strips links, or a
   * recipient reading on another device, still has what the login page asks for. It never goes in
   * the subject, which mail logs, archives and notification previews keep in clear.
   */
  private String setupEmailBody(
      String escapedUsername, String resetToken, SetupEmailWording wording) {
    String link = passwordSetupLink(resetToken);
    StringBuilder content = new StringBuilder();
    content.append(PlatformEmailLayout.paragraph(wording.greeting().formatted(escapedUsername)));
    content.append(PlatformEmailLayout.paragraph(wording.intro()));
    if (link == null) {
      content.append(PlatformEmailLayout.paragraph(wording.codeOnlyHint()));
    } else {
      content.append(PlatformEmailLayout.button(link, wording.action()));
      content.append(PlatformEmailLayout.paragraph(wording.linkHint()));
    }
    content.append(PlatformEmailLayout.code(resetToken));
    content.append(
        PlatformEmailLayout.paragraph(wording.validity().formatted(TOKEN_VALIDITY_MINUTES)));
    content.append(PlatformEmailLayout.paragraph(wording.closing()));
    return platformEmailLayout.render(
        Tenant.DEFAULT_TENANT_UUID, wording.subject(), content.toString());
  }

  /** Null when the platform has no base URL configured: the email then carries the code alone. */
  private String passwordSetupLink(String resetToken) {
    String baseUrl = openAEVConfig.getBaseUrl();
    return StringUtils.hasText(baseUrl) ? baseUrl + PASSWORD_SETUP_URI + resetToken : null;
  }

  public void requestEmailChange(User user, String newEmail) {
    String confirmationCode = randomUtils.getRandomAlphanumeric(64);
    ReservedKeyValidator.validateUserEmailPattern(newEmail);

    Optional<User> duplicate = userRepository.findByEmailIgnoreCase(newEmail);
    if (duplicate.isPresent()) {
      // use bad request and not Conflict to prevent account enumeration
      throw new BadRequestException("Requested new email already belongs to an existing account.");
    }

    synchronized (emailChangeConfirmationTokenMap) {
      emailChangeConfirmationTokenMap.put(
          user.getId(), new EmailChangeRequest(confirmationCode, newEmail));
    }

    String confirmLink =
        openAEVConfig.getBaseUrl() + "/api/me/confirm-email-change/" + confirmationCode;

    // Send the confirmation link to the NEW address, so the change only takes effect once its
    // holder
    // confirms it. The recipient carries only the new address and no platform account, which the
    // email injector already supports for non-platform recipients.
    User newAddressRecipient = new User();
    // Give the transient recipient an id so the email injector's execution traces can reference it,
    // as EmailExecutor.buildSyntheticRecipient does; it is never persisted.
    newAddressRecipient.setId(UUID.randomUUID().toString());
    newAddressRecipient.setEmail(newEmail);
    String confirmSubject = "OpenAEV email change to " + newEmail + " requested";
    // The current address learns a change was requested, without the confirmation link, so the
    // account owner can react if they did not start it.
    String noticeSubject = "OpenAEV email change requested";

    tenantTx.executeNew(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> {
          String confirmBody = emailChangeConfirmationBody(confirmLink);
          String noticeBody = emailChangeNoticeBody(user);
          // The two deliveries are independent: sendEmail throws on a failed delivery, so a failure
          // of one must not suppress the other. The current-address notice is attempted even when
          // the confirmation delivery fails (the owner is still warned), and a notice-only failure
          // does not abort a request whose confirmation link is already out. A failed confirmation
          // delivery is surfaced, so the caller learns the change was not actually set in motion.
          RuntimeException confirmFailure = null;
          try {
            mailingService.sendEmail(confirmSubject, confirmBody, List.of(newAddressRecipient));
          } catch (RuntimeException e) {
            confirmFailure = e;
          }
          try {
            mailingService.sendEmail(noticeSubject, noticeBody, List.of(user));
          } catch (RuntimeException e) {
            log.warn("Email-change notice to the current address could not be delivered", e);
          }
          if (confirmFailure != null) {
            throw confirmFailure;
          }
        });
  }

  private String emailChangeConfirmationBody(String confirmLink) {
    return platformEmailLayout.render(
        Tenant.DEFAULT_TENANT_UUID,
        "Confirm your new email address",
        PlatformEmailLayout.paragraph("Hi,")
            + PlatformEmailLayout.paragraph(
                "This address was submitted as the new email address for an OpenAEV account."
                    + " The change will only take effect after you confirm it from this"
                    + " address.")
            + PlatformEmailLayout.button(confirmLink, "Confirm the email change")
            + PlatformEmailLayout.paragraph(
                "The link is valid for %s minutes.".formatted(TOKEN_VALIDITY_MINUTES))
            + PlatformEmailLayout.paragraph(
                "If you did not expect this, you can ignore this message."));
  }

  private String emailChangeNoticeBody(User user) {
    return platformEmailLayout.render(
        Tenant.DEFAULT_TENANT_UUID,
        "Email change requested",
        PlatformEmailLayout.paragraph("Hi %s,".formatted(escapeForEmailBody(user.getName())))
            + PlatformEmailLayout.paragraph(
                "A request to change your account's email address on OpenAEV was submitted."
                    + " The change will only take effect after it is confirmed from the new"
                    + " address.")
            + PlatformEmailLayout.paragraph(
                "If you have not requested this change yourself, please take steps to secure"
                    + " your account."));
  }

  public User confirmEmailChange(String confirmationCode) {
    Map.Entry<String, EmailChangeRequest> ecr = null;
    synchronized (emailChangeConfirmationTokenMap) {
      for (Map.Entry<String, EmailChangeRequest> entry :
          emailChangeConfirmationTokenMap.entrySet()) {
        if (entry.getValue().confirmationCode().equals(confirmationCode)) {
          ecr = entry;
          break;
        }
      }
    }

    if (ecr == null) {
      throw new ElementNotFoundException("Email change request not found");
    }

    Optional<User> user = userRepository.findById(ecr.getKey());
    if (user.isEmpty()) {
      throw new ElementNotFoundException("Could not find user");
    }

    String previousEmail = user.get().getEmail();
    user.get().setEmail(ecr.getValue().newEmail());
    User saved = userRepository.save(user.get());
    notifyPreviousAddressOfChange(previousEmail, saved.getEmail());
    return saved;
  }

  // Escape a value embedded in an email body that is processed by FreeMarker and then rendered as
  // HTML: htmlEscape neutralises tags and <#...>/<@...> directives (all start with '<'); breaking
  // "${" and "#{" stops FreeMarker interpolation. The value is caller-controlled (a quoted
  // @Email local part can carry these metacharacters).
  static String escapeForEmailBody(String raw) {
    if (raw == null) {
      return "";
    }
    return HtmlUtils.htmlEscape(raw).replace("${", "&#36;{").replace("#{", "&#35;{");
  }

  // Tell the previous address that the change was applied, so the account owner can react if they
  // did not start it. Independent delivery: a failure here must not undo a change that has already
  // taken effect, so the whole body — recipient construction and the transactional send — is
  // guarded
  // (the executeNew begin/commit itself can throw, e.g. UnexpectedRollbackException).
  private void notifyPreviousAddressOfChange(String previousEmail, String newEmail) {
    // Nothing to warn about when there is no previous address or the address did not actually
    // change
    // (a replay of the confirmation code within its validity window yields previous == new).
    if (previousEmail == null
        || previousEmail.isBlank()
        || previousEmail.equalsIgnoreCase(newEmail)) {
      return;
    }
    try {
      User previousAddressRecipient = new User();
      previousAddressRecipient.setId(UUID.randomUUID().toString());
      previousAddressRecipient.setEmail(previousEmail);
      String subject = "OpenAEV account email changed";
      tenantTx.executeNew(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> {
            String body =
                platformEmailLayout.render(
                    Tenant.DEFAULT_TENANT_UUID,
                    "Your email address was changed",
                    PlatformEmailLayout.paragraph("Hi,")
                        + PlatformEmailLayout.paragraph(
                            "Your OpenAEV account's email address was changed to %s."
                                .formatted(escapeForEmailBody(newEmail)))
                        + PlatformEmailLayout.paragraph(
                            "If you did not make this change, please take steps to secure your"
                                + " account."));
            mailingService.sendEmail(subject, body, List.of(previousAddressRecipient));
          });
    } catch (RuntimeException e) {
      log.warn("Email-change completion notice to the previous address could not be delivered", e);
    }
  }

  public void sendEmailChangeConfirmationEmail(User user) {
    String subject = "OpenAEV email was changed to " + user.getEmail();
    tenantTx.executeNew(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> {
          String body =
              platformEmailLayout.render(
                  Tenant.DEFAULT_TENANT_UUID,
                  "Your email address was changed",
                  PlatformEmailLayout.paragraph(
                          "Hi %s,".formatted(escapeForEmailBody(user.getName())))
                      + PlatformEmailLayout.paragraph(
                          "Your OpenAEV account's email address was successfully changed to this"
                              + " address."));
          mailingService.sendEmail(subject, body, List.of(user));
        });
  }

  /**
   * Loads the lazy teams, tags and organizations a response serializes, in the scope an
   * authenticated request without tenant selector reads under: the tenants {@code user} is a member
   * of. For an endpoint that answers before a request scope exists (the login, the password reset):
   * the lazy collections are otherwise read after the transaction, with no scope, and come back
   * empty.
   *
   * <p>Needs the active transaction that loaded {@code user}: {@link
   * TenantScopedTransaction#setScopeOnCurrentTransaction} throws an {@link IllegalStateException}
   * without one. A member of no tenant does not reach it: that user reads nothing in a request
   * either, and the associations are initialized with no scope change.
   *
   * <p>The scope moves with {@code setScopeOnCurrentTransaction}, the only primitive that takes
   * several tenants, so the transaction also runs at the system clearance of those tenants while
   * the associations load. Teams, tags and organizations carry no marking. Both scopes are put back
   * before returning.
   *
   * @param user the user, as the transaction loaded it
   * @return {@code user}, with the three associations initialized
   */
  public User hydrateInMembershipScope(User user) {
    TxCtx membershipScope =
        tenantScopeResolver.resolve(
            Set.of(),
            new LinkedHashSet<>(tenantMembershipCacheManager.findTenantIdsByUserId(user.getId())));
    if (membershipScope instanceof TxCtx.Missing) {
      // A member of no tenant reads nothing, in a request as here
      initializeResponseAssociations(user);
      return user;
    }
    try (TenantScopedTransaction.CapturedScope callerScope =
        tenantTx.captureScopeOfCurrentTransaction()) {
      tenantTx.setScopeOnCurrentTransaction(membershipScope);
      initializeResponseAssociations(user);
    }
    return user;
  }

  private static void initializeResponseAssociations(User user) {
    Hibernate.initialize(user.getTeams());
    Hibernate.initialize(user.getTags());
    user.loadOrganizations();
  }

  /**
   * Applies a change of password for the specified account and reset token
   *
   * @param token the reset token; must be valid and associated with the user account
   * @param input change password input object
   * @return a User object for the affected user account
   * @throws InputValidationException if the token does not exist or is not associated with the user
   *     account
   */
  public User resetPassword(String token, ChangePasswordInput input)
      throws InputValidationException {
    String userId = null;
    synchronized (resetTokenMap) {
      for (Map.Entry<String, String> entry : resetTokenMap.entrySet()) {
        if (entry.getValue().equals(token)) {
          userId = entry.getKey(); // don't break out
        }
      }
    }

    if (userId == null) {
      throw new AccessDeniedException("Invalid credentials");
    }

    String password = input.getPassword();
    String passwordValidation = input.getPasswordValidation();
    if (!passwordValidation.equals(password)) {
      throw new InputValidationException("password_validation", "Bad password validation");
    }
    // Hydrated before the save: the save reads the user's collections with no scope, and an
    // association read there stays empty for the response
    User changeUser =
        hydrateInMembershipScope(
            userRepository.findById(userId).orElseThrow(ElementNotFoundException::new));
    changeUser.setPassword(encodeUserPassword(password));
    User savedUser = userRepository.save(changeUser);
    synchronized (resetTokenMap) {
      resetTokenMap.remove(userId);
    }
    // Security: a password reset kills every live session of the user
    sessionManager.invalidateUserSession(userId);
    return savedUser;
  }

  /**
   * checks a reset token exists
   *
   * @param token the reset token
   * @return true if it exists
   */
  public boolean getResetToken(String token) {
    // The map is keyed by user id: the token is a value
    synchronized (resetTokenMap) {
      return resetTokenMap.containsValue(token);
    }
  }

  /**
   * Validates a user's password against their stored hash.
   *
   * @param user the user to validate
   * @param password the plaintext password to check
   * @return true if the password matches
   */
  public boolean isUserPasswordValid(User user, String password) {
    return StringUtils.hasLength(password)
        && StringUtils.hasLength(user.getPassword())
        && passwordEncoder.matches(password, user.getPassword());
  }

  /**
   * Creates a new security session for the user.
   *
   * <p>Sets up the Spring Security context with the user's authentication details.
   *
   * @param user the user to create a session for
   */
  public void createUserSession(User user) {
    Authentication authentication = buildAuthenticationToken(user);
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
  }

  /**
   * Encodes a plaintext password using Argon2.
   *
   * @param password the plaintext password
   * @return the encoded password hash
   */
  public String encodeUserPassword(String password) {
    return passwordEncoder.encode(password);
  }

  /** Returns true if the given user has at least one API token. */
  @Transactional(readOnly = true)
  public boolean userHasToken(String userId) {
    return tokenRepository.existsByUserId(userId);
  }

  /**
   * Creates a new API token for a user with a random value.
   *
   * @param user the user to create a token for
   */
  public void createUserToken(User user) {
    createUserToken(user, UUID.randomUUID().toString());
  }

  /**
   * Creates a new API token for a user with a specific value.
   *
   * @param user the user to create a token for
   * @param discreteToken the specific token value to use
   * @return the created token
   */
  public Token createUserToken(User user, String discreteToken) {
    Token token = new Token();
    token.setUser(user);
    token.setCreated(now());
    token.setValue(discreteToken);
    Token createdToken = tokenRepository.save(token);
    logTokenCreated(createdToken);
    return createdToken;
  }

  /** Delete an existing API token */
  public void deleteUserToken(Token token) {
    tokenRepository.delete(token);
    logTokenDeleted(token);
  }

  public Token renewUserToken(String tokenId) {
    User user =
        userRepository
            .findById(currentUser().getId())
            .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    // Reserved/service accounts (service-*@openaev.invalid, connector-*@openaev.invalid) never log
    // in as themselves: anyone who authenticates as one only got there by replaying a disclosed
    // bearer token. Self-renewal would let that holder keep indefinite control of the credential
    // (and lock out whoever rotates it), defeating the admin-only rotation path.
    if (ReservedKeyValidator.isReservedUserEmail(user.getEmail())) {
      throw new AccessDeniedException(
          "Service accounts cannot self-renew their token; an administrator must rotate it");
    }
    Token token = tokenRepository.findById(tokenId).orElseThrow(ElementNotFoundException::new);
    if (!user.equals(token.getUser())) {
      throw new AccessDeniedException("You are not allowed to renew this token");
    }
    deleteUserToken(token);

    return createUserToken(user, UUID.randomUUID().toString());
  }

  /**
   * Emits an audit event for a token creation.
   *
   * @param createdToken the token that was created
   */
  private void logTokenCreated(Token createdToken) {
    AuditLogger auditLogger = auditLoggerProvider.getIfAvailable();
    if (auditLogger == null) {
      return;
    }
    User actor = currentUserOrNull();
    String tokenUserId = createdToken.getUser() != null ? createdToken.getUser().getId() : null;
    Map<String, Object> contextData = new LinkedHashMap<>();
    contextData.put("token_id", createdToken.getId());
    contextData.put("token_user_id", tokenUserId);
    contextData.put("actor_user_id", actor != null ? actor.getId() : null);
    contextData.put("token_created_at", createdToken.getCreated());

    auditLogger.logEvent(
        AuditEvent.builder()
            .eventType(EventType.MUTATION)
            .eventScope(AuditEventScope.CREATE)
            .eventStatus(EventStatus.SUCCESS)
            .resourceType(ResourceType.TOKEN)
            .resourceId(createdToken.getId())
            .contextData(contextData)
            .message("User token created")
            .origin(actor != null ? AuditEventOrigin.REQUEST : AuditEventOrigin.SYSTEM)
            .build());
  }

  /**
   * Emits an audit event for a token deleted.
   *
   * @param token the token that was deleted
   */
  private void logTokenDeleted(Token token) {
    AuditLogger auditLogger = auditLoggerProvider.getIfAvailable();
    if (auditLogger == null) {
      return;
    }
    User actor = currentUserOrNull();
    String tokenUserId = token.getUser() != null ? token.getUser().getId() : null;
    Map<String, Object> contextData = new LinkedHashMap<>();
    contextData.put("token_id", token.getId());
    contextData.put("token_user_id", tokenUserId);
    contextData.put("actor_user_id", actor != null ? actor.getId() : null);
    contextData.put("token_deleted_at", Instant.now());

    auditLogger.logEvent(
        AuditEvent.builder()
            .eventType(EventType.MUTATION)
            .eventScope(AuditEventScope.DELETE)
            .eventStatus(EventStatus.SUCCESS)
            .resourceType(ResourceType.TOKEN)
            .resourceId(token.getId())
            .contextData(contextData)
            .message("User token deleted")
            .origin(actor != null ? AuditEventOrigin.REQUEST : AuditEventOrigin.SYSTEM)
            .build());
  }

  public Optional<User> findByTokenAndTenantId(
      @NotBlank final String token, @NotBlank final String tenantId) {
    return this.userRepository.findByTokenAndTenantId(token, tenantId);
  }

  public Optional<User> findByToken(@NotBlank final String token) {
    return this.userRepository.findByToken(token);
  }

  /**
   * Returns the currently authenticated user, or {@code null} when the execution context has no
   * authenticated user (startup datapacks, scenario imports, scheduled jobs). Use this instead of
   * {@link #currentUser()} in code paths that may run outside an authenticated request.
   */
  public User currentUserOrNull() {
    OpenAEVPrincipal principal = SessionHelper.currentUser();
    if (principal instanceof OpenAEVAnonymous) {
      return null;
    }
    return findWithRoles(principal.getId()).orElse(null);
  }

  public User currentUser() {
    User user;
    // If we don't have the cache, we get it
    if (adminCache == null) {
      adminCache = cacheManager.getCache("adminUsers");
    }
    // If the cache is available
    if (adminCache != null) {
      // We try to check if the user is in the cache
      user = adminCache.get(SessionHelper.currentUser().getId(), User.class);
      // If not, we get it
      if (user == null) {
        user =
            findWithRoles(SessionHelper.currentUser().getId())
                .orElseThrow(() -> new ElementNotFoundException("Current user not found"));

        // If the user is admin, we put him in cache
        if (user.isAdmin()) {
          adminCache.put(SessionHelper.currentUser().getId(), user);
        }
      }
    } else {
      // If for some reason, the cache is unavailable, we just get the user and return it
      user =
          findWithRoles(SessionHelper.currentUser().getId())
              .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    }
    return user;
  }

  /**
   * Returns a user whose capabilities the caller evaluates, with the roles of its groups.
   *
   * <p>For a caller off the request thread, such as the stream, that has no user of its own to load
   * through {@link #currentUser()}.
   */
  public User userWithRoles(@NotBlank final String userId) {
    return findWithRoles(userId)
        .orElseThrow(() -> new ElementNotFoundException("User not found with id: " + userId));
  }

  /**
   * Loads the user so that the roles of its groups, an eager association read with the user, are
   * read in scope: a tenant role is a row of an active table and a load with no scope reads none.
   *
   * <p>With no transaction open, the load runs in a read-only one scoped to the tenants the user
   * belongs to: read-only, as the repository's own {@code findById} is, so that a managed entity
   * the request's session holds pending is not written by it. A user with no membership is loaded
   * as is: the rows of a platform role are readable whatever the scope. In a transaction already
   * open the load takes the scope and the read-only state of that transaction, the request's or the
   * job's.
   */
  private Optional<User> findWithRoles(String userId) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      return userRepository.findById(userId);
    }
    List<String> tenantIds = tenantMembershipCacheManager.findTenantIdsByUserId(userId);
    if (tenantIds.isEmpty()) {
      return userRepository.findById(userId);
    }
    TxCtx scope = TxCtx.forTenants(tenantIds);
    return tenantTx.executeReadOnly(
        scope,
        () -> {
          Optional<User> user = userRepository.findById(userId);
          if (user.isEmpty()) {
            return user;
          }
          return GroupRolesInScope.needsReload(entityManager, user.get())
              ? loadRolesFromTheDatabase(user.get(), scope)
              : user;
        });
  }

  /**
   * Reads again the groups of {@code held} the load has to hand out, and their roles. A load by id
   * of a user or a group the session already holds, read with no scope or in another tenant's
   * scope, hands out that instance with the groups and roles of its first read: the eager
   * associations are not read again.
   *
   * <p>When the session holds no pending change, {@code held} is refreshed first, so a group the
   * earlier load missed is added; the groups already resident before that, whose roles are not the
   * roles of the scope, are then refreshed in turn ({@link GroupRolesInScope#withDifferingRoles}).
   * When the session holds one, a refresh would replace the pending state of a group, so the user
   * is loaded in a persistence context of its own, which the caller's entities never join: the
   * result is detached, and the caller's session holds its own state unchanged.
   */
  private Optional<User> loadRolesFromTheDatabase(User held, TxCtx scope) {
    if (entityManager.unwrap(Session.class).isDirty()) {
      return tenantTx.executeNew(scope, () -> userRepository.findById(held.getId()));
    }
    entityManager.refresh(held);
    GroupRolesInScope.withDifferingRoles(entityManager, held.getUnscopedGroups())
        .forEach(entityManager::refresh);
    return Optional.of(held);
  }

  /**
   * Builds a Spring Security authentication token for a user.
   *
   * <p>Creates a pre-authenticated token with the user's roles (ROLE_USER, and ROLE_ADMIN if
   * applicable) and principal information.
   *
   * @param user the user to build a token for
   * @return the authentication token
   */
  public static PreAuthenticatedAuthenticationToken buildAuthenticationToken(
      @NotNull final User user) {
    List<SimpleGrantedAuthority> roles = new ArrayList<>();
    roles.add(new SimpleGrantedAuthority(ROLE_USER));
    if (user.isAdmin()) {
      roles.add(new SimpleGrantedAuthority(ROLE_ADMIN));
    }

    OpenAEVPrincipal principal =
        new DefaultOpenAEVPrincipal(user.getId(), roles, user.isAdmin(), user.getLang());

    return new PreAuthenticatedAuthenticationToken(principal, "", roles);
  }

  public Optional<User> findByEmailIgnoreCase(String email) {
    return userRepository.findByEmailIgnoreCase(email);
  }

  /**
   * Grants the auto-assign groups of the given tenants to an already persisted user. Used when a
   * user joins a tenant outside of the create/update flows, i.e. when attached from a tenant
   * screen.
   *
   * <p>Evicts the user's marking clearance cache: this is a {@code users_groups} write, and a stale
   * cached clearance can only ever be too permissive, never too strict.
   */
  @Transactional(rollbackFor = Exception.class)
  public void assignAutoAssignGroups(
      @NotBlank final String userId, @NotNull final Collection<String> tenantIds) {
    if (tenantIds.isEmpty()) {
      return;
    }
    User user = user(userId);
    assignAutoAssignGroups(user, tenantIds, false);
    userRepository.save(user);
    markingClearanceCacheManager.evictForUser(userId);
  }

  /**
   * Grants the default-assign groups of the scopes the user just entered: the platform scope at
   * creation, plus every tenant freshly attached. Scopes the user already belonged to are skipped,
   * so a group deliberately removed from a user is never re-granted by a later update. Never
   * removes an existing group membership.
   *
   * <p>Each applicable group is granted through {@link UserGroupMembershipService}, one {@code
   * users_groups} row at a time: it is already a no-op for a group the user holds, so there is no
   * need to read the user's current groups here first.
   */
  private void assignAutoAssignGroups(
      User user, Collection<String> tenantIds, boolean includePlatformScope) {
    autoAssignGroups(tenantIds, includePlatformScope)
        .forEach(group -> userGroupMembershipService.addMembership(user.getId(), group.getId()));
  }

  /**
   * Sets the auto-assign groups on a user that has not been saved yet. Only for a new user: its
   * groups are complete in memory, so setting them cannot drop a row it never loaded.
   */
  private void grantAutoAssignGroupsToNewUser(
      User user, Collection<String> tenantIds, boolean includePlatformScope) {
    List<Group> applicableGroups = autoAssignGroups(tenantIds, includePlatformScope);
    if (applicableGroups.isEmpty()) {
      return;
    }
    List<Group> current = new ArrayList<>(user.getUnscopedGroups());
    for (Group group : applicableGroups) {
      if (!current.contains(group)) {
        current.add(group);
      }
    }
    user.setGroups(current);
  }

  private List<Group> autoAssignGroups(Collection<String> tenantIds, boolean includePlatformScope) {
    if (!includePlatformScope && tenantIds.isEmpty()) {
      return List.of();
    }
    Specification<Group> spec =
        includePlatformScope ? GroupSpecification.defaultUserAssignablePlatform() : null;
    for (String tenantId : tenantIds) {
      Specification<Group> tenantSpec = GroupSpecification.defaultUserAssignableTenant(tenantId);
      spec = spec == null ? tenantSpec : spec.or(tenantSpec);
    }
    return groupRepository.findAll(spec);
  }

  /**
   * Revokes the groups of the given tenants from an already persisted user. Used when a user leaves
   * a tenant outside of the update flow, i.e. when detached from a tenant screen.
   *
   * <p>Evicts the user's marking clearance cache: a removed group can only shrink clearance, and a
   * stale, larger cached entry would fail open.
   *
   * @throws IllegalStateException when the transaction's tenant scope does not hold every tenant of
   *     {@code tenantIds}
   */
  @Transactional(rollbackFor = Exception.class)
  public void revokeTenantGroups(
      @NotBlank final String userId, @NotNull final Collection<String> tenantIds) {
    if (tenantIds.isEmpty()) {
      return;
    }
    // Groups are read in the transaction's scope: a tenant outside it has its groups left in place
    // without a word.
    tenantTx.requireScopeCovers(tenantIds);
    User user = user(userId);
    revokeTenantGroups(user, tenantIds);
    User savedUser = userRepository.save(user);
    markingClearanceCacheManager.evictForUser(userId);
    sessionManager.refreshUserSessions(savedUser);
  }

  /**
   * Drops every group scoped to a tenant the user just left: a group grants capabilities inside its
   * own tenant only, so keeping it would leave access to a tenant the user no longer belongs to.
   * Platform groups and the groups of the remaining tenants are untouched.
   *
   * <p>Each revoked group is removed through {@link UserGroupMembershipService}, one {@code
   * users_groups} row at a time, from the group side: the groups to revoke are only read off the
   * user here, never mutated on it.
   */
  /**
   * Removes the user from the teams of these tenants and from the simulation and scenario audiences
   * of these tenants, so a user who leaves a tenant is no longer one of its players. The caller's
   * transaction scope must cover these tenants.
   */
  public void removeTenantPlayerLinks(
      @NotBlank final String userId, @NotNull final Collection<String> tenantIds) {
    tenantIds.forEach(
        tenantId -> {
          userRepository.removeTeamsOfTenant(userId, tenantId);
          userRepository.removeSimulationTeamUsersOfTenant(userId, tenantId);
          userRepository.removeScenarioTeamUsersOfTenant(userId, tenantId);
        });
  }

  private void revokeTenantGroups(User user, Collection<String> tenantIds) {
    if (tenantIds.isEmpty()) {
      return;
    }
    user.getUnscopedGroups().stream()
        .filter(group -> group.getTenant() != null && tenantIds.contains(group.getTenant().getId()))
        .map(Group::getId)
        .toList()
        .forEach(groupId -> userGroupMembershipService.removeMembership(user.getId(), groupId));
  }
}

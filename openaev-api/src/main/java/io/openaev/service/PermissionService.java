package io.openaev.service;

import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;

import io.openaev.aop.AccessControlAspect;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.model.autonomous.AutonomousRun;
import io.openaev.database.repository.EvaluationRepository;
import io.openaev.database.repository.ObjectiveRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.service.account.CallerRightsInTenant;
import io.openaev.service.account.PrivilegeEscalationValidator;
import io.openaev.service.autonomous.AutonomousRunService;
import io.openaev.service.chaining.ConditionService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.chaining.WorkflowService;
import jakarta.validation.constraints.NotNull;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@RequiredArgsConstructor
@Service
public class PermissionService {

  // TODO: today settings are necessary to login -> review that
  private static final EnumSet<ResourceType> RESOURCES_OPEN =
      EnumSet.of(
          ResourceType.PLAYER,
          ResourceType.TEAM,
          ResourceType.PLATFORM_SETTING,
          ResourceType.VULNERABILITY,
          ResourceType.TAG,
          ResourceType.ATTACK_PATTERN,
          ResourceType.DOMAIN,
          ResourceType.KILL_CHAIN_PHASE,
          ResourceType.ORGANIZATION,
          // INJECTOR is open for READ/SEARCH because multiple views (e.g. threat arsenal)
          // need to list injectors for filtering, and injector names are not sensitive.
          ResourceType.INJECTOR,
          ResourceType.MAPPER,
          // NOTIFIER is open for READ/SEARCH so any user can pick notifiers when creating
          // notification triggers; write operations stay gated by tenant settings capabilities
          // and notifier_configuration is masked in outputs for users without those capabilities
          // (see NotifierApi).
          ResourceType.NOTIFIER,
          ResourceType.NEWS_FEED);

  private static final EnumSet<ResourceType> RESOURCES_MANAGED_BY_GRANTS =
      EnumSet.of(
          ResourceType.SCENARIO,
          ResourceType.SIMULATION,
          ResourceType.AUTONOMOUS_RUN,
          ResourceType.SIMULATION_OR_SCENARIO,
          ResourceType.THREAT_ARSENAL,
          ResourceType.ATOMIC_TESTING);

  private static final EnumSet<ResourceType> RESOURCES_USING_PARENT_PERMISSION =
      EnumSet.of(
          ResourceType.INJECT,
          ResourceType.INJECTOR_CONTRACT,
          ResourceType.OBJECTIVE,
          ResourceType.EVALUATION,
          ResourceType.WORKFLOW,
          ResourceType.STEP,
          ResourceType.CONDITION,
          ResourceType.AUTONOMOUS_RUN);

  private final GrantService grantService;
  private final InjectService injectService;
  private final AutonomousRunService autonomousRunService;
  private final ObjectiveRepository objectiveRepository;
  private final EvaluationRepository evaluationRepository;
  private final WorkflowService workflowService;
  private final StepService stepService;
  private final ConditionService conditionService;
  private final CallerRightsInTenant callerRightsInTenant;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;

  /**
   * Resolves the resource with {@link TxCtx#missing()}, in the scope of the current transaction. An
   * {@code INJECT} is loaded inside a tenant scope the caller names, so it is refused here for
   * every caller, an admin included: use {@link #hasPermissionInTenant} with the tenant of the
   * inject.
   *
   * @throws IllegalArgumentException when {@code resourceType} is {@link ResourceType#INJECT}
   */
  @Transactional
  public boolean hasPermission(
      @NotNull final User user,
      Optional<AccessControlAspect.HttpMappingInfo> httpMappingInfo,
      String resourceId,
      ResourceType resourceType,
      Action action) {
    if (ResourceType.INJECT.equals(resourceType)) {
      throw new IllegalArgumentException(
          "An inject is resolved in a tenant scope: use hasPermissionInTenant");
    }
    return checkPermission(
        user,
        httpMappingInfo,
        resourceId,
        resourceType,
        action,
        TxCtx.missing(),
        () -> resolveTarget(TxCtx.missing(), resourceId, resourceType, action));
  }

  /**
   * Prepares a check of one resource that {@link #hasPermission(User, Optional, CheckedResource)}
   * then evaluates in each tenant of a request scope. Only the caller's rights follow the tenant of
   * an evaluation. The parent of a sub-resource does not: it is resolved at most once, by the first
   * evaluation that needs it, in the scope of the request's transaction, and an inject in {@code
   * ctx}'s read scope. A parent outside that scope is not found.
   *
   * @param ctx the request's tenant scope
   */
  public CheckedResource checkedResource(
      TxCtx ctx, String resourceId, ResourceType resourceType, Action action) {
    return new CheckedResource(
        resourceId,
        resourceType,
        action,
        ctx,
        () -> resolveTarget(ctx, resourceId, resourceType, action));
  }

  /** The check of {@link #hasPermission(User, Optional, String, ResourceType, Action)}. */
  @Transactional
  public boolean hasPermission(
      @NotNull final User user,
      Optional<AccessControlAspect.HttpMappingInfo> httpMappingInfo,
      CheckedResource resource) {
    return checkPermission(
        user,
        httpMappingInfo,
        resource.resourceId,
        resource.resourceType,
        resource.action,
        resource.ctx,
        resource::parent);
  }

  /**
   * The same check, run in the tenant {@code ctx} names. For callers no request binds a {@code
   * TxCtx} for, such as the stream listeners: resolving a parent permission loads the child row (an
   * inject, an autonomous run), which a v2-active table hides from an unscoped transaction, and
   * which a not-yet-active table (an inject) needs {@code ctx} for explicitly.
   */
  @Transactional(readOnly = true)
  public boolean hasPermissionInTenant(
      TxCtx ctx,
      @NotNull final User user,
      String resourceId,
      ResourceType resourceType,
      Action action) {
    return checkPermission(
        user,
        Optional.empty(),
        resourceId,
        resourceType,
        action,
        ctx,
        () -> resolveTarget(ctx, resourceId, resourceType, action));
  }

  /**
   * The user with the capabilities, grants and tenant bypass its groups give in {@code tenantId},
   * next to its platform groups: a grant counts in the tenant of the group that holds it, and a
   * platform group's grant in every tenant. A view for one decision, never persisted: see {@link
   * UserMapper#withRightsIn}.
   *
   * @param user the user the decision is about, as the request loaded it
   * @param tenantId the tenant the decision is taken in
   */
  public User rightsIn(@NotNull final User user, @NotNull final String tenantId) {
    return UserMapper.withRightsIn(user, tenantId);
  }

  /**
   * The user with the capabilities, grants and tenant bypass its platform groups give, for the
   * decision of a request whose scope names no tenant: no tenant stands in for the missing one, so
   * a group of the default tenant counts for nothing. A view for one decision, never persisted: see
   * {@link UserMapper#withPlatformRightsOnly}.
   *
   * @param user the user the decision is about, as the request loaded it
   */
  public User platformRightsOf(@NotNull final User user) {
    return UserMapper.withPlatformRightsOnly(user);
  }

  /**
   * Whether {@code decision} holds for {@code caller} in {@code tenantId}, on the caller as {@link
   * #rightsIn} gives it. For a permission decision a handler takes in its own code, on rows it
   * returns: those rows follow the request scope, which can name several tenants, so the decision
   * is taken in the tenant of the rows it gates.
   *
   * @param tenantId the tenant of the rows the decision gates
   * @param caller the caller, as the request loaded it
   * @param decision a check of this service on the caller it is given, such as {@link
   *     #hasCapabilityPermission}
   */
  public boolean holdsInTenant(
      @NotNull final String tenantId, @NotNull final User caller, final Predicate<User> decision) {
    return decision.test(rightsIn(caller, tenantId));
  }

  public boolean holdsCapabilityInTenant(
      @NotNull final String tenantId,
      @NotNull final User user,
      final @NotNull ResourceType resourceType,
      @NotNull final Action action) {
    return holdsInTenant(
        tenantId, user, caller -> hasCapabilityPermission(caller, resourceType, action));
  }

  /**
   * Whether {@code decision} holds in every tenant of {@code ctx}, as {@link #holdsInTenant}
   * evaluates it. For a decision taken before the rows are read, or on rows whose tenant is not
   * known: they can come from any tenant of the scope. A scope that names no tenant takes the
   * decision on the caller's platform rights.
   *
   * @param ctx the request scope
   * @param caller the caller, as the request loaded it
   * @param decision a check of this service on the caller it is given, such as {@link
   *     #hasPermission}
   */
  public boolean holdsInScope(
      @NotNull final TxCtx ctx, @NotNull final User caller, final Predicate<User> decision) {
    Set<String> tenantIds = tenantIdsFromHTTPCtx(ctx);
    if (tenantIds.isEmpty()) {
      return decision.test(platformRightsOf(caller));
    }
    return tenantIds.stream().allMatch(tenantId -> holdsInTenant(tenantId, caller, decision));
  }

  /**
   * The user, as a response describes it in {@code tenantId}: a view built by {@link
   * UserMapper#toResponseView}, whose capabilities and flags come from the groups it holds there.
   * When the request's scope does not hold that tenant, as on the non-prefixed route whose {@code
   * X-Tenant-Ids} header names other tenants, its groups are read again there by {@link
   * CallerRightsInTenant#describeIn}. An admin needs none, its flag is on its user row. The user
   * given is left untouched, serializing the groups of the request's own scope.
   *
   * @param user the user, as the request loaded it
   * @param ctx the request scope
   * @param tenantId the tenant the response describes the user in
   */
  public User describedIn(
      @NotNull final User user, @NotNull final TxCtx ctx, @NotNull final String tenantId) {
    if (UserMapper.isPlatformRightsOnly(user)) {
      // A view of platform rights holds no tenant: there are no roles of one to describe.
      return user;
    }
    if (rolesToLoad(user, ctx, tenantId)) {
      return callerRightsInTenant.describeIn(user, tenantId);
    }
    return UserMapper.toResponseView(user, tenantId);
  }

  /**
   * Whether the user is a member of the tenant; a deleted tenant counts for none. Read through the
   * membership cache, which opens no Hibernate session: safe on a request that lasts, such as a
   * stream.
   */
  public boolean isMemberOfTenant(@NotNull final String userId, @NotNull final String tenantId) {
    return tenantMembershipCacheManager.findTenantIdsByUserId(userId).contains(tenantId);
  }

  /**
   * The user, as a response describes it in the default tenant, for an endpoint whose transaction
   * has no tenant scope: a view built by {@link CallerRightsInTenant#describeIn}. Its groups are
   * only read again when the default tenant is one of the user's memberships and the user is not an
   * admin, whose flag is on its user row.
   *
   * @param user the user, as the transaction loaded it
   */
  public User describedInDefaultTenant(@NotNull final User user) {
    if (UserMapper.isPlatformRightsOnly(user)) {
      return user;
    }
    boolean memberOfDefaultTenant =
        tenantMembershipCacheManager
            .findTenantIdsByUserId(user.getId())
            .contains(Tenant.DEFAULT_TENANT_UUID);
    if (!user.isAdmin()
        && memberOfDefaultTenant
        && TransactionSynchronizationManager.isActualTransactionActive()) {
      return callerRightsInTenant.describeIn(user, Tenant.DEFAULT_TENANT_UUID);
    }
    return UserMapper.toResponseView(user, Tenant.DEFAULT_TENANT_UUID);
  }

  private boolean rolesToLoad(User user, TxCtx ctx, String tenantId) {
    boolean rolesRead =
        !(ctx instanceof TxCtx.Restricted restricted) || restricted.tenantIds().contains(tenantId);
    return !user.isAdmin()
        && !rolesRead
        && TransactionSynchronizationManager.isActualTransactionActive();
  }

  /**
   * Takes {@code decision} once in each tenant of {@code ctx}, as {@link #holdsInTenant} evaluates
   * it. For a list whose rows can come from several tenants and whose decision, such as "every row,
   * or only the granted ones", must hold in the tenant of each row. A row of a tenant outside the
   * scope gets the decision only when it holds in every tenant of the scope. A scope that names no
   * tenant takes the decision once, on the caller's platform rights.
   *
   * @param ctx the request scope
   * @param caller the caller, as the request loaded it
   * @param decision a check of this service on the caller it is given, such as {@link
   *     #hasCapabilityPermission}
   */
  public TenantDecision decideInEachTenant(
      @NotNull final TxCtx ctx, @NotNull final User caller, final Predicate<User> decision) {
    Set<String> tenantIds = tenantIdsFromHTTPCtx(ctx);
    if (tenantIds.isEmpty()) {
      return new TenantDecision(Set.of(), decision.test(platformRightsOf(caller)));
    }
    Set<String> holding = new HashSet<>();
    for (String tenantId : tenantIds) {
      if (holdsInTenant(tenantId, caller, decision)) {
        holding.add(tenantId);
      }
    }
    return new TenantDecision(holding, holding.size() == tenantIds.size());
  }

  /**
   * A row filter that applies {@code decision} in the tenant of each row: the rows of a tenant
   * where it holds pass {@code rows.apply(true)}, the others {@code rows.apply(false)}. The filter
   * has no tenant predicate when the decision is the same in every tenant, and two branches
   * otherwise, whatever the number of tenants.
   *
   * @param ctx the request scope
   * @param caller the caller, as the request loaded it
   * @param decision a check of this service on the caller it is given, as {@link
   *     #decideInEachTenant} takes it
   * @param rows the filter of the rows of one tenant, given the decision taken there
   */
  public <T extends Base> Specification<T> filterInEachTenant(
      @NotNull final TxCtx ctx,
      @NotNull final User caller,
      final Predicate<User> decision,
      final Function<Boolean, Specification<T>> rows) {
    TenantDecision taken = decideInEachTenant(ctx, caller, decision);
    if (taken.everywhere() || taken.nowhere()) {
      return rows.apply(taken.everywhere());
    }
    Specification<T> holdingRows = tenantIn(taken.holding());
    return holdingRows
        .and(rows.apply(true))
        .or(Specification.not(holdingRows).and(rows.apply(false)));
  }

  /**
   * Lists the rows {@code decision} lets the caller read, deciding in the tenant of each row: the
   * rows of {@code all} whose tenant passes it, and the rows of {@code granted}. Reads one of the
   * two lists when the decision is the same in every tenant, both otherwise.
   *
   * @param ctx the request scope
   * @param caller the caller, as the request loaded it
   * @param decision a check of this service on the caller it is given, as {@link
   *     #decideInEachTenant} takes it
   * @param all every row the caller could read
   * @param granted the rows the caller holds a grant on
   * @param tenantOf the tenant of a row of {@code all}
   * @param idOf the identifier of a row, to list a row of both lists once
   */
  public <R> List<R> listInEachTenant(
      @NotNull final TxCtx ctx,
      @NotNull final User caller,
      final Predicate<User> decision,
      final Supplier<List<R>> all,
      final Supplier<List<R>> granted,
      final Function<R, String> tenantOf,
      final Function<R, String> idOf) {
    TenantDecision taken = decideInEachTenant(ctx, caller, decision);
    if (taken.everywhere()) {
      return all.get();
    }
    if (taken.nowhere()) {
      return granted.get();
    }
    Map<String, R> readable = new LinkedHashMap<>();
    all.get().stream()
        .filter(row -> taken.holdsIn(tenantOf.apply(row)))
        .forEach(row -> readable.put(idOf.apply(row), row));
    granted.get().forEach(row -> readable.putIfAbsent(idOf.apply(row), row));
    return List.copyOf(readable.values());
  }

  private static <T extends Base> Specification<T> tenantIn(Set<String> tenantIds) {
    return (root, query, cb) -> root.get("tenant").get("id").in(tenantIds);
  }

  /**
   * A decision taken in each tenant of a request scope.
   *
   * @param holding the tenants of the scope where the decision holds
   * @param everywhere whether it holds in every tenant of the scope, or, for a scope that names no
   *     tenant, for the caller's platform rights
   */
  public record TenantDecision(Set<String> holding, boolean everywhere) {

    /** Whether the decision holds for a row of {@code tenantId}. */
    public boolean holdsIn(String tenantId) {
      return everywhere || holding.contains(tenantId);
    }

    /** Whether it holds for no row. */
    public boolean nowhere() {
      return !everywhere && holding.isEmpty();
    }
  }

  private boolean checkPermission(
      @NotNull final User user,
      Optional<AccessControlAspect.HttpMappingInfo> httpMappingInfo,
      String resourceId,
      ResourceType resourceType,
      Action action,
      TxCtx scope,
      Supplier<Target> parent) {

    // admin user bypasses all checks
    if (user.isAdmin()) {
      return true;
    }

    // BYPASS scope must match the scope of the requested resource:
    //  - platform BYPASS  +  platform-scoped resource  → OK
    //  - tenant   BYPASS  +  tenant-scoped   resource  → OK
    if (isBypassGranted(user, resourceType, action)) {
      return true;
    }

    // if for some reason we are not able to identify the resource we only allow admin
    if (ResourceType.UNKNOWN.equals(resourceType)) {
      return user.isAdmin();
    }

    // If we are searching for resources with parent permission, the search function must handle the
    // permission computation itself.
    // Example: export of injects
    if (RESOURCES_USING_PARENT_PERMISSION.contains(resourceType) && Action.SEARCH.equals(action)) {
      return true;
    }
    // for inject/article the permission will be based on the parent's (scenario/simulation/test)
    // permission
    if (RESOURCES_USING_PARENT_PERMISSION.contains(resourceType)) {
      Target parentTarget = parent.get();
      resourceId = parentTarget.resourceId;
      resourceType = parentTarget.resourceType;
      action = parentTarget.action;
    }

    // if resource is grantable then the search api is open as it will be filtered in the code
    if (RESOURCES_MANAGED_BY_GRANTS.contains(resourceType) && Action.SEARCH.equals(action)) {
      return true;
    }

    // check if the user has the capa first
    boolean hasPermission = hasCapaPermission(user, resourceType, action);

    // check if the user
    if (hasPermission) {
      return true;
    }
    // if the user doesn't have the capa check if the user has a grant
    if (RESOURCES_MANAGED_BY_GRANTS.contains(resourceType)) {
      return hasGrantPermission(user, resourceId, resourceType, action, scope);
    }

    // Specific case: /options endpoints are used to filter tables.
    // In the context of a grantable resource, they  should be accessible if the sourceId associated
    // with the request is a resource on which the user is granted
    if (httpMappingInfo.isEmpty()) {
      return false;
    }
    AccessControlAspect.HttpMappingInfo mappingInfo = httpMappingInfo.get();
    boolean endsWithOptions =
        Arrays.stream(mappingInfo.paths()).anyMatch(path -> path.endsWith("/options"));
    if (endsWithOptions) {
      // Retrieve the request param to check if a source ID is provided
      if (mappingInfo.args().containsKey("sourceId")) {
        String sourceId = mappingInfo.args().get("sourceId").toString();
        return hasGrantPermission(user, sourceId, resourceType, action, scope);
      }
    }
    return false;
  }

  private boolean hasGrantPermission(
      @NotNull final User user,
      final String resourceId,
      @NotNull final ResourceType resourceType,
      @NotNull final Action action,
      @NotNull final TxCtx scope) {
    // user can access search apis but the result will be filtered
    if (Action.SEARCH.equals(action)) {
      return true;
    }

    List<String> resourceIds =
        ResourceType.THREAT_ARSENAL.equals(resourceType) && resourceId != null
            ? grantService.threatArsenalGrantResources(resourceId, decisionTenants(user, scope))
            : Collections.singletonList(resourceId);
    switch (action) {
      case READ:
        return resourceIds.stream().anyMatch(id -> grantService.hasReadGrant(id, user));
      case WRITE, DELETE:
        return resourceIds.stream().anyMatch(id -> grantService.hasWriteGrant(id, user));
      case LAUNCH:
        return resourceIds.stream().anyMatch(id -> grantService.hasLaunchGrant(id, user));
      default:
        return false;
    }
  }

  /**
   * The tenants a grant lookup of {@code user} reads: the tenants of {@code scope}, or, for a scope
   * that names none, the tenant the user's rights are read in. None for a view of platform rights
   * only.
   */
  private static Set<String> decisionTenants(User user, TxCtx scope) {
    Set<String> tenantIds = tenantIdsFromHTTPCtx(scope);
    String rightsTenant = user.scopedTenantId();
    return tenantIds.isEmpty() && rightsTenant != null ? Set.of(rightsTenant) : tenantIds;
  }

  boolean hasCapaPermission(
      @NotNull final User user,
      @NotNull final ResourceType resourceType,
      @NotNull final Action action) {

    if (isOpenResource(resourceType, action)) {
      return true;
    }

    return hasCapabilityPermission(user, resourceType, action);
  }

  /**
   * Checks admin/bypass/capability only, ignoring the open-resource shortcut. Used to decide
   * whether sensitive fields of open resources (e.g. notifier configuration) can be exposed to the
   * user, where the endpoint itself is open but the field is capability-gated.
   */
  public boolean hasCapabilityPermission(
      @NotNull final User user,
      @NotNull final ResourceType resourceType,
      @NotNull final Action action) {

    if (user.isAdmin()) {
      return true;
    }

    if (isBypassGranted(user, resourceType, action)) {
      return true;
    }

    Capability requiredCapability = Capability.of(resourceType, action).orElse(Capability.BYPASS);
    return user.getCapabilities().contains(requiredCapability);
  }

  /**
   * {@link #hasCapabilityPermission} in an explicit tenant, on the user as {@link #rightsIn} gives
   * it. Used when one request reads several tenants (the engine reads of dashboards), each with its
   * own rights.
   */
  public boolean hasCapabilityPermissionInTenant(
      @NotNull final User user,
      @NotNull final String tenantId,
      @NotNull final ResourceType resourceType,
      @NotNull final Action action) {
    return hasCapabilityPermission(rightsIn(user, tenantId), resourceType, action);
  }

  /** Checks whether the user's BYPASS capability covers the requested resource scope. */
  private static boolean isBypassGranted(User user, ResourceType resourceType, Action action) {
    boolean hasPlatformBypass = user.hasPlatformBypass();
    boolean hasTenantBypass = user.hasTenantBypass();
    if (!hasPlatformBypass && !hasTenantBypass) {
      return false;
    }

    Capability requiredCapability = Capability.of(resourceType, action).orElse(null);
    if (requiredCapability == null) {
      // No mapped capability — any BYPASS is sufficient
      return true;
    }

    Set<CapabilityScope> scopes = requiredCapability.getScopes();
    if (scopes.contains(CapabilityScope.PLATFORM) && hasPlatformBypass) {
      return true;
    }
    if (scopes.contains(CapabilityScope.TENANT) && hasTenantBypass) {
      return true;
    }
    return false;
  }

  public boolean hasUserAdminPrivileges(User user) {
    return user.isAdminOrBypass();
  }

  /**
   * Whether the user reads every scenario and simulation, not only the ones it holds a grant on: an
   * admin, a holder of BYPASS (platform or tenant), or a holder of the assessment read right. A
   * simulation read maps to the same capability as a scenario read.
   */
  public boolean readsEveryScenarioAndSimulation(@NotNull final User user) {
    return user.isAdminOrBypass()
        || hasCapabilityPermission(user, ResourceType.SCENARIO, Action.READ);
  }

  /**
   * Whether the user is a platform administrator: the admin flag or the bypass of a platform group,
   * not the bypass of a tenant group. The admin decision on a {@link #rightsIn} view also counts
   * the tenant bypass of that tenant; this decision reads the platform rights only.
   */
  public boolean isPlatformAdministrator(@NotNull final User user) {
    return platformRightsOf(user).isAdminOrBypass();
  }

  /**
   * Whether a user is a platform administrator, as {@link #isPlatformAdministrator(User)} decides
   * it, from the state the database holds: its admin flag, or the all-rights capability among the
   * capabilities of the roles of its platform groups.
   *
   * @param adminFlag the admin flag the user holds in the database
   * @param platformCapabilities the capabilities the roles of the user's platform groups hold in
   *     the database
   */
  public boolean isPlatformAdministratorOnState(
      final boolean adminFlag, @NotNull final Set<Capability> platformCapabilities) {
    return adminFlag || platformCapabilities.contains(Capability.BYPASS);
  }

  /**
   * Writing a platform administrator, its profile, its tenant memberships or its account, takes a
   * platform administrator. The caller is read only when the target is one.
   *
   * @param caller the user who asks for the write
   * @param targetIsPlatformAdministrator whether the target is a platform administrator, as {@link
   *     #isPlatformAdministratorOnState} decides it
   * @throws ForbiddenException when the target is a platform administrator and the caller is not
   */
  public void assertMayWriteUser(
      @NotNull final User caller, final boolean targetIsPlatformAdministrator) {
    PrivilegeEscalationValidator.assertCanWriteUser(
        targetIsPlatformAdministrator, () -> isPlatformAdministrator(caller));
  }

  private Target resolveTarget(
      @NotNull final TxCtx ctx,
      @NotNull final String resourceId,
      @NotNull final ResourceType resourceType,
      @NotNull final Action action) {

    return switch (resourceType) {
      case AUTONOMOUS_RUN -> {
        // autonomous_runs is v2-active: this load is already scoped by the GUC the enclosing
        // transaction carries from its own TxCtx (the controller's, or this method's own ctx
        // when called from hasPermissionInTenant), so it needs no explicit ctx here.
        AutonomousRun run = autonomousRunService.get(resourceId);
        // Parent action rule: READ stays READ, LAUNCH stays LAUNCH, the rest becomes WRITE.
        Action parentAction =
            switch (action) {
              case READ -> Action.READ;
              case LAUNCH -> Action.LAUNCH;
              default -> Action.WRITE;
            };
        yield new Target(run.getParentResourceId(), run.getParentResourceType(), parentAction);
      }
      case INJECT -> {
        // The inject resolves in the request's read scope: outside it, it is not found.
        Inject inject = injectService.inject(ctx, resourceId);
        // Parent action rule: READ stays READ, LAUNCH stays LAUNCH, the rest becomes WRITE.
        Action parentAction =
            switch (action) {
              case READ -> Action.READ;
              case LAUNCH -> Action.LAUNCH;
              default -> Action.WRITE;
            };
        yield new Target(
            inject.getParentResourceId(), inject.getParentResourceType(), parentAction);
      }
      case INJECTOR_CONTRACT -> new Target(resourceId, ResourceType.THREAT_ARSENAL, action);
      case OBJECTIVE -> {
        Objective objective =
            objectiveRepository
                .findById(resourceId)
                .orElseThrow(
                    () ->
                        new ElementNotFoundException("Objective not found with id: " + resourceId));
        // parent action rule: anything non-READ becomes WRITE on the parent
        Action parentAction = (action == Action.READ) ? Action.READ : Action.WRITE;
        yield new Target(
            objective.getParentResourceId(), objective.getParentResourceType(), parentAction);
      }
      case EVALUATION -> {
        Evaluation evaluation =
            evaluationRepository
                .findById(resourceId)
                .orElseThrow(
                    () ->
                        new ElementNotFoundException(
                            "Evaluation not found with id: " + resourceId));
        // parent action rule: anything non-READ becomes WRITE on the parent
        Action parentAction = (action == Action.READ) ? Action.READ : Action.WRITE;
        yield new Target(
            evaluation.getParentResourceId(), evaluation.getParentResourceType(), parentAction);
      }
      case WORKFLOW -> {
        Workflow workflow = workflowService.findById(resourceId);
        // delete/write on a workflow is treated as a write on its parent (simulation/scenario)
        Action parentAction = (action == Action.READ) ? Action.READ : Action.WRITE;
        yield resolveWorkflowTarget(workflow, parentAction);
      }
      case STEP -> {
        Step step = stepService.findById(resourceId);
        Action parentAction = (action == Action.READ) ? Action.READ : Action.WRITE;
        yield resolveWorkflowTarget(step.getWorkflow(), parentAction);
      }
      case CONDITION -> {
        Condition condition = conditionService.findConditionRootById(resourceId);
        Workflow workflow = workflowService.findById(condition.getWorkflowId());
        Action parentAction = (action == Action.READ) ? Action.READ : Action.WRITE;
        yield resolveWorkflowTarget(workflow, parentAction);
      }
      default -> new Target(resourceId, resourceType, action);
    };
  }

  private Target resolveWorkflowTarget(Workflow workflow, Action parentAction) {
    if (workflow.getSimulation() != null) {
      return new Target(workflow.getSimulation().getId(), ResourceType.SIMULATION, parentAction);
    }
    if (workflow.getScenario() != null) {
      return new Target(workflow.getScenario().getId(), ResourceType.SCENARIO, parentAction);
    }
    throw new ElementNotFoundException(
        "Workflow has no associated simulation or scenario: " + workflow.getId());
  }

  /** Used to return Parent resource information */
  private record Target(String resourceId, ResourceType resourceType, Action action) {}

  /** A resource prepared by {@link #checkedResource}, whose parent is resolved at most once. */
  public static final class CheckedResource {

    private final String resourceId;
    private final ResourceType resourceType;
    private final Action action;
    private final TxCtx ctx;
    private final Supplier<Target> parentResolution;
    private Target parent;

    private CheckedResource(
        String resourceId,
        ResourceType resourceType,
        Action action,
        TxCtx ctx,
        Supplier<Target> parentResolution) {
      this.resourceId = resourceId;
      this.resourceType = resourceType;
      this.action = action;
      this.ctx = ctx;
      this.parentResolution = parentResolution;
    }

    private Target parent() {
      if (parent == null) {
        parent = parentResolution.get();
      }
      return parent;
    }
  }

  public static boolean isManagedByGrants(ResourceType resourceType) {
    return RESOURCES_MANAGED_BY_GRANTS.contains(resourceType);
  }

  public static boolean isOpenResource(ResourceType resourceType, Action action) {
    return RESOURCES_OPEN.contains(resourceType)
        && (Action.READ.equals(action) || Action.SEARCH.equals(action));
  }
}

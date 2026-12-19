package io.openaev.service.engine;

import io.openaev.annotation.AllowRawJdbc;
import io.openaev.config.MarkedTables;
import io.openaev.context.MarkingCtx;
import io.openaev.context.MarkingScopeSupplier;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Grant;
import io.openaev.database.model.User;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.security.EngineReadScope;
import io.openaev.engine.security.EngineSecurityRegistry;
import io.openaev.engine.security.EngineSecurityRegistry.EntitySecurity;
import io.openaev.engine.security.EngineSecurityRegistry.ResourceAccess;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PermissionService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.UserService;
import java.sql.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;

/**
 * Resolves what the current reader may see of the search engine, from the source of truth: the
 * capabilities through {@link PermissionService}, the grants of the user, and the marking clearance
 * the SQL rewrite uses for the same request. The engine only applies the result as id filters; no
 * rule is re-implemented in the queries.
 *
 * <p>Resolved per request, never cached: a capability, grant or marking change applies on the next
 * read, and the documents already indexed (the history of past simulations) are covered by the same
 * ids.
 *
 * <p>Behind the {@link PreviewFeature#MARKING} preview feature as a whole: with the feature off,
 * every reader is unrestricted and dashboards keep the tenant filter only, as before.
 */
@Service
@AllowRawJdbc(
    reason =
        "lists the marked assets outside the reader's clearance: the statement inspector would hide"
            + " exactly those rows from an ORM query, so the lookup must not go through it. Reads"
            + " asset ids only, scoped to the tenants of the request.")
public class EngineReadScopeResolver {

  /**
   * Marked assets of the tenants in scope whose markings are not all held: the negation of {@code
   * is_marking_set_allowed}, against the same clearance.
   */
  static final String HIDDEN_ASSETS_SQL =
      "SELECT a.asset_id, a.tenant_id FROM assets a"
          + " WHERE a.tenant_id = ANY(?)"
          + " AND cardinality(COALESCE(a.marking_ids, '{}'::text[])) > 0"
          + " AND NOT (COALESCE(a.marking_ids, '{}'::text[]) <@ ?::text[])";

  private static final String ASSETS_TABLE = "assets";

  private final PermissionService permissionService;
  private final UserService userService;
  private final MarkingScopeSupplier markingScopeSupplier;
  private final MarkedTables markedTables;
  private final JdbcTemplate jdbcTemplate;
  private final PreviewFeatureService previewFeatureService;

  /**
   * Explicit constructor for {@code @Lazy}: Lombok does not copy it onto the parameters. The lazy
   * services sit high in the graph (PermissionService -> InjectService -> ...), which reaches back
   * here through AttackPatternService.
   */
  public EngineReadScopeResolver(
      @Lazy PermissionService permissionService,
      @Lazy UserService userService,
      MarkingScopeSupplier markingScopeSupplier,
      MarkedTables markedTables,
      JdbcTemplate jdbcTemplate,
      @Lazy PreviewFeatureService previewFeatureService) {
    this.permissionService = permissionService;
    this.userService = userService;
    this.markingScopeSupplier = markingScopeSupplier;
    this.markedTables = markedTables;
    this.jdbcTemplate = jdbcTemplate;
    this.previewFeatureService = previewFeatureService;
  }

  /**
   * The scope of the current user for the tenants of {@code ctx}.
   *
   * @param ctx the tenant scope of the request
   * @return what the reader may see; unrestricted for everyone when {@link PreviewFeature#MARKING}
   *     is off
   */
  public EngineReadScope resolve(TxCtx ctx) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return EngineReadScope.unrestricted(null);
    }
    User user = userService.currentUser();
    if (user.isAdmin()) {
      return EngineReadScope.unrestricted(null);
    }

    // Capabilities are held per tenant, and one request can read several: each tenant's rules come
    // from the user's rights in that tenant, never from the ambient one. A scope not restricted to
    // tenants (no HTTP reader has one) gets no tenant rules: it fails closed.
    if (!(ctx instanceof TxCtx.Restricted restricted)) {
      return new EngineReadScope(false, Map.of(), null);
    }
    Map<String, Set<String>> hiddenAssetIds = hiddenAssetIdsByTenant(restricted);
    Map<String, EngineReadScope.TenantRules> tenantRules = new HashMap<>();
    boolean seesEverything = true;
    for (String tenantId : restricted.tenantIds()) {
      User rights = permissionService.rightsIn(user, tenantId);
      EngineReadScope.TenantRules rules =
          rulesIn(rights, grantedIdsOf(rights), hiddenAssetIds.getOrDefault(tenantId, Set.of()));
      tenantRules.put(tenantId, rules);
      seesEverything &= rules.seesEverything();
    }
    if (seesEverything) {
      return EngineReadScope.unrestricted(null);
    }
    return new EngineReadScope(false, tenantRules, null);
  }

  /**
   * The scope of the current user for the dashboard global search. With {@link
   * PreviewFeature#MARKING} on, the same scope as every other read ({@link #resolve}). With it off,
   * the search keeps its former grant scope, while the other reads are unrestricted: in each tenant
   * where the user does not read every scenario and simulation, a scenario or a simulation needs a
   * grant on its own id, a document tied to them follows its simulation, else its scenario, else is
   * kept, and every other type is kept. No capability per type, no marking.
   *
   * @param ctx the tenant scope of the request
   * @return what the reader may find through the search
   */
  public EngineReadScope resolveForSearch(TxCtx ctx) {
    if (previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return resolve(ctx);
    }
    if (!(ctx instanceof TxCtx.Restricted restricted)) {
      return new EngineReadScope(false, Map.of(), null);
    }
    User user = userService.currentUser();
    PermissionService.TenantDecision readsEverything =
        permissionService.decideInEachTenant(
            ctx, user, permissionService::readsEveryScenarioAndSimulation);
    if (readsEverything.everywhere()) {
      return EngineReadScope.unrestricted(null);
    }
    Map<String, EngineReadScope.TenantRules> tenantRules = new HashMap<>();
    for (String tenantId : restricted.tenantIds()) {
      tenantRules.put(
          tenantId,
          readsEverything.holdsIn(tenantId)
              ? EngineReadScope.TenantRules.ALL
              : searchGrantRules(grantedIdsOf(permissionService.rightsIn(user, tenantId))));
    }
    return new EngineReadScope(false, tenantRules, null);
  }

  private static EngineReadScope.TenantRules searchGrantRules(
      Map<Grant.GRANT_RESOURCE_TYPE, Set<String>> grantedIds) {
    Set<String> scenarios = grantedIds.getOrDefault(Grant.GRANT_RESOURCE_TYPE.SCENARIO, Set.of());
    Set<String> simulations =
        grantedIds.getOrDefault(Grant.GRANT_RESOURCE_TYPE.SIMULATION, Set.of());
    Map<String, List<EngineReadScope.GrantKey>> grantFilters = new HashMap<>();
    grantFilters.put(
        EsBase.SCENARIO_ENTITY, List.of(new EngineReadScope.GrantKey("base_id", scenarios)));
    grantFilters.put(
        EsBase.SIMULATION_ENTITY, List.of(new EngineReadScope.GrantKey("base_id", simulations)));
    List<EngineReadScope.GrantKey> tiedKeys =
        List.of(
            new EngineReadScope.GrantKey("base_simulation_side", simulations),
            new EngineReadScope.GrantKey("base_scenario_side", scenarios));
    EsBase.TIED_ENTITIES.forEach(entity -> grantFilters.put(entity, tiedKeys));
    return new EngineReadScope.TenantRules(
        false, EngineSecurityRegistry.entities().keySet(), grantFilters, Set.of(), Set.of());
  }

  /**
   * What the user may read in one tenant, from their rights there ({@link
   * PermissionService#rightsIn}, taken once for the tenant) and that tenant's hidden assets.
   */
  private EngineReadScope.TenantRules rulesIn(
      User rights,
      Map<Grant.GRANT_RESOURCE_TYPE, Set<String>> grantedIds,
      Set<String> hiddenAssetIds) {
    Set<String> readableEntities = new HashSet<>();
    Map<String, List<EngineReadScope.GrantKey>> grantFilters = new HashMap<>();
    boolean everythingReadable = true;
    for (Map.Entry<String, EntitySecurity> entry : EngineSecurityRegistry.entities().entrySet()) {
      EntitySecurity security = entry.getValue();
      if (!security.requiredAccess().stream().allMatch(access -> holds(rights, access))) {
        everythingReadable = false;
        continue;
      }
      readableEntities.add(entry.getKey());
      if (security.grantManaged() && !holds(rights, security.grantBypass())) {
        everythingReadable = false;
        List<EngineReadScope.GrantKey> keys = new ArrayList<>();
        security
            .grantKeys()
            .forEach(
                key ->
                    keys.add(
                        new EngineReadScope.GrantKey(
                            key.field(),
                            grantedIds.getOrDefault(key.grantResourceType(), Set.of()))));
        grantFilters.put(entry.getKey(), keys);
      }
    }
    return everythingReadable
        ? new EngineReadScope.TenantRules(true, Set.of(), Map.of(), hiddenAssetIds, Set.of())
        : new EngineReadScope.TenantRules(
            false,
            readableEntities,
            grantFilters,
            hiddenAssetIds,
            EngineSecurityRegistry.PARENT_REQUIRED_ENTITIES);
  }

  /**
   * The marked assets the reader may not see, per tenant of the request. Empty when markings are
   * not enforced on {@code assets} (preview feature off, or table not active): dashboards then show
   * what the REST API shows. The clearance is the one of the SQL rewrite for the same request; a
   * marking belongs to one tenant, so a marking held in one tenant never unhides another tenant's
   * asset.
   */
  Map<String, Set<String>> hiddenAssetIdsByTenant(TxCtx.Restricted ctx) {
    if (markedTables.get(ASSETS_TABLE) == null) {
      return Map.of();
    }
    MarkingCtx clearance = markingScopeSupplier.clearanceFor(ctx);
    List<String> held =
        clearance instanceof MarkingCtx.Restricted granted ? granted.markingIds() : List.of();
    String[] tenantIds = ctx.tenantIds().toArray(String[]::new);
    String[] markingIds = held.toArray(String[]::new);
    Map<String, Set<String>> hidden = new HashMap<>();
    jdbcTemplate.query(
        HIDDEN_ASSETS_SQL,
        statement -> {
          Array tenants = statement.getConnection().createArrayOf("varchar", tenantIds);
          Array markings = statement.getConnection().createArrayOf("text", markingIds);
          statement.setArray(1, tenants);
          statement.setArray(2, markings);
        },
        (RowCallbackHandler)
            row ->
                hidden
                    .computeIfAbsent(row.getString(2), tenantId -> new HashSet<>())
                    .add(row.getString(1)));
    return hidden;
  }

  private boolean holds(User rights, ResourceAccess access) {
    return permissionService.hasCapabilityPermission(
        rights, access.resourceType(), access.action());
  }

  /**
   * The ids the user holds a grant on, by resource type, through the groups of the tenant {@code
   * rights} is taken in and the platform groups: a grant counts in the tenant of the group that
   * holds it.
   */
  private Map<Grant.GRANT_RESOURCE_TYPE, Set<String>> grantedIdsOf(User rights) {
    return rights.getResourceGrants().entrySet().stream()
        .collect(
            Collectors.groupingBy(
                entry -> entry.getValue().type(),
                Collectors.mapping(Map.Entry::getKey, Collectors.toSet())));
  }
}

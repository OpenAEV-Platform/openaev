package io.openaev.database.repository;

import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetType;
import io.openaev.database.raw.RawIndexedAsset;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface AssetRepository
    extends CrudRepository<Asset, String>, JpaSpecificationExecutor<Asset> {

  /**
   * Tenant-scoped primary-key lookup. A plain {@code findById} reads in the scope of the
   * transaction, which may hold several tenants, so a user-supplied id can load another tenant's
   * asset. Constraining on {@code tenant_id} excludes cross-tenant reads. Used when snapshotting a
   * scope rule's asset display name.
   */
  Optional<Asset> findByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  List<Asset> findAllByIdInAndTenantId(Collection<String> ids, @NotNull String tenantId);

  /**
   * The assets among the given ids that belong to the given tenant. Refuses a null id list, as
   * {@code findAllById} does.
   */
  default List<Asset> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  /**
   * Hostname lookup scoped by the transaction alone (the statement inspector restricts the rows to
   * the request's tenant scope and markings). Hostnames are stored lower-case, so callers pass
   * lower-case keys. Used by the XTM counterpart lookup another product runs on our assets.
   */
  List<Asset> findAllByHostnameIn(Collection<String> hostnames);

  /** The assets of one tenant whose hostname is one of the given lower-case keys. */
  List<Asset> findAllByTenantIdAndHostnameIn(String tenantId, Collection<String> hostnames);

  /**
   * Feeds the {@code asset} search index with the whole asset inventory: every asset type except
   * security platforms, which have their own index and never surface in the inventory (mirrors
   * {@code AssetService.searchAssets}). Host-only columns come from the Endpoint subclass rows of
   * the single {@code assets} table and are simply null elsewhere.
   *
   * <p>An asset is re-indexed when it changes itself or when anything denormalized into its
   * document changes (injects, their simulation / scenario, findings), and the returned {@code
   * asset_indexed_at} carries that same maximum so the incremental indexing cursor cannot skip a
   * document.
   */
  @Query(
      value =
          "WITH changes AS ("
              + "SELECT a.asset_id, a.asset_updated_at AS changed_at FROM assets a WHERE a.asset_type <> '"
              + AssetType.Values.SECURITY_PLATFORM_TYPE
              + "' AND a.asset_updated_at > :from "
              + "UNION ALL "
              + "SELECT ia.asset_id, i.inject_updated_at FROM injects_assets ia "
              + "JOIN injects i ON ia.inject_id = i.inject_id "
              + "JOIN assets a ON ia.asset_id = a.asset_id AND a.asset_type <> '"
              + AssetType.Values.SECURITY_PLATFORM_TYPE
              + "' WHERE i.inject_updated_at > :from "
              + "UNION ALL "
              + "SELECT ia.asset_id, e.exercise_updated_at FROM injects_assets ia "
              + "JOIN injects i ON ia.inject_id = i.inject_id "
              + "JOIN exercises e ON i.inject_exercise = e.exercise_id "
              + "JOIN assets a ON ia.asset_id = a.asset_id AND a.asset_type <> '"
              + AssetType.Values.SECURITY_PLATFORM_TYPE
              + "' WHERE e.exercise_updated_at > :from "
              + "UNION ALL "
              + "SELECT ia.asset_id, s.scenario_updated_at FROM injects_assets ia "
              + "JOIN injects i ON ia.inject_id = i.inject_id "
              + "JOIN scenarios s ON i.inject_scenario = s.scenario_id "
              + "JOIN assets a ON ia.asset_id = a.asset_id AND a.asset_type <> '"
              + AssetType.Values.SECURITY_PLATFORM_TYPE
              + "' WHERE s.scenario_updated_at > :from "
              + "UNION ALL "
              + "SELECT fl.finding_location_asset_id, f.finding_updated_at FROM findings f "
              + "JOIN finding_locations fl ON fl.finding_location_id = f.finding_location_id "
              + "JOIN assets a ON fl.finding_location_asset_id = a.asset_id AND a.asset_type <> '"
              + AssetType.Values.SECURITY_PLATFORM_TYPE
              + "' WHERE f.finding_updated_at > :from"
              + "), "
              + "ranked_assets AS ("
              + "SELECT asset_id, max(changed_at) AS asset_sort FROM changes "
              + "GROUP BY asset_id ORDER BY asset_sort ASC LIMIT :limit"
              + "), "
              + "findings_agg AS ("
              + "SELECT fl.finding_location_asset_id AS asset_id, array_agg(f.finding_id) AS asset_findings "
              + "FROM findings f "
              + "JOIN finding_locations fl ON fl.finding_location_id = f.finding_location_id "
              + "JOIN ranked_assets ra ON ra.asset_id = fl.finding_location_asset_id "
              + "GROUP BY fl.finding_location_asset_id"
              + "), "
              + "tags_agg AS ("
              + "SELECT at.asset_id, array_agg(DISTINCT at.tag_id) AS asset_tags "
              + "FROM assets_tags at JOIN ranked_assets ra ON ra.asset_id = at.asset_id GROUP BY at.asset_id"
              + "), "
              + "ex_agg AS ("
              + "SELECT ia.asset_id, "
              + "array_agg(DISTINCT i.inject_exercise) FILTER ( WHERE i.inject_exercise IS NOT NULL ) as asset_exercises, "
              + "array_agg(DISTINCT i.inject_scenario) FILTER ( WHERE i.inject_scenario IS NOT NULL ) as asset_scenarios "
              + "FROM injects_assets ia JOIN ranked_assets ra ON ra.asset_id = ia.asset_id JOIN injects i ON i.inject_id = ia.inject_id "
              + "GROUP BY ia.asset_id"
              + ") "
              + "SELECT a.asset_id, a.asset_type, a.asset_category, a.asset_name, a.asset_external_reference, "
              + "a.asset_subcategory, a.asset_criticality, a.asset_internet_facing, a.asset_url, "
              + "a.asset_ips, a.asset_hostname, a.endpoint_platform, a.endpoint_arch, "
              + "a.asset_mac_addresses, a.asset_seen_ip, a.asset_created_at, a.asset_updated_at, "
              // Host-only flag: the column has DEFAULT FALSE, so non-host rows carry false in SQL
              // even though the attribute is meaningless for them. Project NULL instead, like the
              // other host-only fields, so an is_eol filter never matches a web app or AI target.
              + "CASE WHEN a.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' THEN a.endpoint_is_eol END AS endpoint_is_eol, "
              + "a.asset_description, a.tenant_id, "
              + "ra.asset_sort as asset_indexed_at, "
              + "fa.asset_findings, ta.asset_tags, xa.asset_exercises, xa.asset_scenarios "
              + "FROM assets a "
              + "JOIN ranked_assets ra ON ra.asset_id = a.asset_id "
              + "LEFT JOIN findings_agg fa ON fa.asset_id = a.asset_id "
              + "LEFT JOIN tags_agg ta ON ta.asset_id = a.asset_id "
              + "LEFT JOIN ex_agg xa ON xa.asset_id = a.asset_id "
              + "ORDER BY ra.asset_sort ASC;",
      nativeQuery = true)
  List<RawIndexedAsset> findForIndexing(@Param("from") Instant from, @Param("limit") int limit);

  // Category + platform are returned so target chips can render the same category-aware icon as
  // detail pages (see TargetSimple.target_category / target_subtype).
  @Query(
      value =
          "SELECT DISTINCT i.inject_exercise, a.asset_id, a.asset_name, "
              + "a.asset_category, a.endpoint_platform "
              + "FROM assets a "
              + "INNER JOIN injects_assets ia ON a.asset_id = ia.asset_id "
              + "INNER JOIN injects i ON ia.inject_id = i.inject_id "
              + "WHERE i.inject_exercise in :exerciseIds",
      nativeQuery = true)
  List<Object[]> assetsByExerciseIds(Set<String> exerciseIds);

  @Query(
      value =
          "SELECT DISTINCT ia.inject_id, a.asset_id, a.asset_name, "
              + "a.asset_category, a.endpoint_platform "
              + "FROM assets a "
              + "INNER JOIN injects_assets ia ON a.asset_id = ia.asset_id "
              + "WHERE ia.inject_id in :injectIds",
      nativeQuery = true)
  List<Object[]> assetsByInjectIds(Set<String> injectIds);

  List<Asset> findByTenantId(String tenantId);

  /**
   * Freshness: the assets of a tenant whose last observation crossed the stale threshold inside a
   * window, i.e. last seen in {@code [from, to)} where {@code to} is now minus the threshold. Each
   * one turned STALE during the window. An asset never observed has no verdict; security platforms
   * are sources, not targets, and are left out.
   */
  @Query(
      "SELECT a FROM Asset a WHERE a.tenant.id = :tenantId AND a.type <> 'SecurityPlatform'"
          + " AND a.lastSeen IS NOT NULL AND a.lastSeen >= :from AND a.lastSeen < :to"
          + " ORDER BY a.lastSeen, a.id")
  List<Asset> findAssetsLastSeenBetween(
      @Param("tenantId") String tenantId,
      @Param("from") Instant from,
      @Param("to") Instant to,
      Pageable pageable);

  /**
   * Business criticality, display name and seen IP for a set of asset ids, as {@code [assetId,
   * AssetCriticality, name, seenIp]} rows. Used by the attack-path chokepoint score (findings
   * weighted by criticality), to label an endpoint node with its asset name, and to show the
   * endpoint's seen (primary) IP on the map instead of its full IP list. JPQL (not native) so the
   * tenant filter still applies.
   */
  @Query("SELECT a.id, a.criticality, a.name, a.seenIp FROM Asset a WHERE a.id IN :ids")
  List<Object[]> findCriticalityNameAndSeenIpByIds(Set<String> ids);

  /**
   * The ids, among {@code ids}, of the assets the current transaction can read. JPQL (not native)
   * so the tenant filter and the marking clearance of the reader both apply: an asset the reader is
   * not cleared for is simply absent from the result, as from every other read of the table.
   */
  @Query("SELECT a.id FROM Asset a WHERE a.id IN :ids")
  Set<String> findIdsByIdIn(@Param("ids") java.util.Collection<String> ids);

  /**
   * Name-based option search over EVERY asset type except security platforms (endpoints - agent
   * based or agentless -, AI targets, cloud / web / network / generic assets). Findings can attach
   * to any asset, so filter options (e.g. notification trigger criteria) must propose the full
   * inventory, not only endpoints. The category is returned so pickers can group options by asset
   * category. JPQL (not native) so the tenant filter still applies. The {@code name} parameter must
   * be non-null (empty string matches everything): a null bind parameter inside {@code concat(...)}
   * is typed as bytea by PostgreSQL and fails.
   *
   * <p>{@code lower()} is applied to the bind parameter, not to the whole concatenation: Hibernate
   * renders JPQL {@code concat} as the {@code ||} operator, and JSqlParser 5.2 cannot parse a
   * function call whose argument is a concatenation containing a bind parameter ({@code
   * lower('%'||?||'%')}). Because {@code assets} is a scope-filtered table, every statement against
   * it goes through {@link io.openaev.config.ScopeStatementInspector}, which is fail-closed and
   * refuses SQL it cannot parse. Keeping {@code ||} as the outermost operator keeps it parseable.
   */
  @Query(
      "SELECT a.id, a.name, a.category FROM Asset a "
          + "WHERE a.type <> 'SecurityPlatform' "
          + "AND lower(a.name) LIKE concat('%', lower(:name), '%') "
          // id tie-breaker: names are not unique, and a fixed page size over a
          // non-deterministic order would return unstable option subsets
          + "ORDER BY a.name, a.id")
  List<Object[]> findAllOptionsByName(@Param("name") String name, Pageable pageable);

  /** Ids of the assets of a category and a tenant named {@code name} (lower case), one excluded. */
  @Query(
      "SELECT a.id FROM Asset a WHERE a.category = :category AND a.tenant.id = :tenantId"
          + " AND lower(a.name) = :name AND a.id <> :excluded ORDER BY a.id")
  List<String> findIdsByCategoryAndLowerName(
      @Param("category") AssetCategory category,
      @Param("tenantId") String tenantId,
      @Param("excluded") String excluded,
      @Param("name") String name,
      Pageable pageable);
}

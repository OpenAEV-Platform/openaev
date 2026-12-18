package io.openaev.database.repository;

import io.openaev.database.model.AssetType;
import io.openaev.database.model.Endpoint;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface EndpointRepository
    extends CrudRepository<Endpoint, String>, JpaSpecificationExecutor<Endpoint> {

  List<Endpoint> findAllByIdInAndTenantId(Collection<String> ids, @NotNull String tenantId);

  /**
   * The endpoints among the given ids that belong to the given tenant. Refuses a null id list, as
   * {@code findAllById} does.
   */
  default List<Endpoint> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  // Asset.activityStatus is a @Formula property, so Hibernate expects a result-set column literally
  // named "activityStatus" when hydrating an Endpoint from a native query. A bare "select e.*" does
  // not produce it, which breaks every native Endpoint fetch (e.g. agent registration). Every
  // native
  // query returning Endpoint entities must therefore append this expression (mirrors the formula in
  // Asset, with asset_id qualified as e.asset_id so it stays unambiguous when other tables are
  // joined). Aliased in double quotes so the label case matches the property name exactly.
  String ACTIVITY_STATUS_SELECT =
      ", (CASE"
          + " WHEN e.asset_last_seen IS NOT NULL AND EXISTS (SELECT 1 FROM parameters p"
          + " WHERE p.tenant_id = e.tenant_id AND p.parameter_key = 'asset_stale_after_days'"
          + " AND (CASE WHEN p.parameter_value ~ '^[0-9]+$'"
          + " THEN to_number(p.parameter_value, '99999') ELSE 0 END) > 0"
          + " AND date_part('epoch', now() - e.asset_last_seen) > (CASE WHEN"
          + " p.parameter_value ~ '^[0-9]+$' THEN to_number(p.parameter_value, '99999')"
          + " ELSE 0 END) * 86400)"
          + " THEN 'STALE'"
          + " WHEN NOT EXISTS (SELECT 1 FROM agents ag WHERE ag.agent_asset = e.asset_id)"
          + " THEN 'AGENTLESS'"
          + " WHEN EXISTS (SELECT 1 FROM agents ag WHERE ag.agent_asset = e.asset_id"
          + " AND ag.agent_last_seen > now() - interval '1 hour') THEN 'ACTIVE'"
          + " ELSE 'INACTIVE' END) AS \"activityStatus\"";

  // The asset_hostname / asset_ips / asset_mac_addresses columns now live on the Asset base and
  // can be populated for non-endpoint assets (web, cloud, network categories), so every native
  // query hydrating Endpoint entities must filter on the discriminator explicitly.
  @Query(
      value =
          "select e.*"
              + ACTIVITY_STATUS_SELECT
              + " from assets e where e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' and e.asset_hostname = :hostname and e.asset_ips && cast(:ips as text[]) and e.tenant_id = :tenantId",
      nativeQuery = true)
  List<Endpoint> findByHostnameAndAtleastOneIp(
      @NotBlank final @Param("hostname") String hostname,
      @NotNull final @Param("ips") String[] ips,
      @NotNull final @Param("tenantId") String tenantId);

  // Native: array overlap and ANY on text[] columns have no JPQL form. Read-only, no side effect.
  // The values come in lower case: the stored IPs are compared in lower case too (IPv6).
  @Query(
      value =
          "select e.*"
              + ACTIVITY_STATUS_SELECT
              + " from assets e where e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' and e.tenant_id = :tenantId and ("
              + "string_to_array(lower(array_to_string(e.asset_ips, ',')), ',')"
              + " && cast(:values as text[])"
              + " or lower(e.asset_seen_ip) = any(cast(:values as text[]))"
              + " or lower(e.asset_hostname) = any(cast(:values as text[]))) order by e.asset_id",
      nativeQuery = true)
  List<Endpoint> findAllByTenantIdAndIpOrHostnameIn(
      @NotNull @Param("tenantId") String tenantId, @NotNull @Param("values") String[] values);

  /**
   * The stored / requested MAC overlap is expressed with the array operator {@code &&} rather than
   * with {@code unnest(...)} in a FROM clause. {@code assets} is a scope-filtered table, so every
   * statement against it goes through {@link io.openaev.config.ScopeStatementInspector}, which is
   * fail-closed and refuses table functions it has not reviewed. Normalising the requested MACs
   * through {@code array_to_string} / {@code string_to_array} keeps the whole predicate expressible
   * as scalar functions. The {@code cardinality} guard preserves the previous semantics for an
   * empty request: {@code string_to_array('', ',')} yields {@code {''}}, which would otherwise
   * match a stored empty string.
   */
  @Query(
      value =
          "select e.*"
              + ACTIVITY_STATUS_SELECT
              + " from assets e where e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' and LOWER(e.asset_hostname) = LOWER(:hostname) and e.tenant_id = :tenantId "
              // LATERAL is a noise word for a function-call FROM item in PostgreSQL: identical
              // semantics and identical plan. It is however the marker TenantStatementInspector /
              // ScopeStatementInspector use to accept one (see filterFromItem). Without it,
              // activating assets pulls this query into rewriting and it is refused fail-closed,
              // breaking endpoint lookup by hostname and MAC, which is the agent registration path.
              + "and exists (select 1 from LATERAL unnest(e.asset_mac_addresses) as mac "
              + "where mac = any(select LOWER(REPLACE(REPLACE(m, ':', ''), '-', '')) from LATERAL unnest(cast(:macAddresses as text[])) as m))",
      nativeQuery = true)
  List<Endpoint> findByHostnameAndAtleastOneMacAddress(
      @Param("hostname") String hostname,
      @Param("macAddresses") String[] macAddresses,
      @NotNull @Param("tenantId") String tenantId);

  @Query(
      value =
          "select e.*"
              + ACTIVITY_STATUS_SELECT
              + " from assets e where e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' and e.asset_mac_addresses && cast(:macAddresses as text[]) and e.tenant_id = :tenantId order by e.asset_id",
      nativeQuery = true)
  List<Endpoint> findByAtleastOneMacAddress(
      @NotNull final @Param("macAddresses") String[] macAddresses,
      @NotNull @Param("tenantId") String tenantId);

  @Query(
      value =
          "select e.*"
              + ACTIVITY_STATUS_SELECT
              + " from assets e where e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "' and e.asset_external_reference = :externalReference and e.tenant_id = :tenantId order by e.asset_id",
      nativeQuery = true)
  List<Endpoint> findByExternalReference(
      @NotNull final @Param("externalReference") String externalReference,
      @NotNull @Param("tenantId") String tenantId);

  @Query(
      "SELECT a FROM Inject i"
          + " JOIN i.assets a"
          + " WHERE ("
          + "   :simulationOrScenarioId is NULL AND i.exercise.id is NULL AND i.scenario.id IS NULL"
          + "   OR (i.exercise.id = :simulationOrScenarioId"
          + "   OR i.scenario.id = :simulationOrScenarioId)"
          + " ) AND (:name IS NULL OR lower(a.name) LIKE concat('%', lower(cast(coalesce(:name, '') as string)), '%'))"
          // injects_assets may now reference non-endpoint assets (e.g. AI targets)
          + " AND TYPE(a) = Endpoint")
  List<Endpoint> findAllBySimulationOrScenarioIdAndName(String simulationOrScenarioId, String name);

  @Query(
      value =
          "SELECT DISTINCT e.*"
              + ACTIVITY_STATUS_SELECT
              + " FROM assets e "
              + "INNER JOIN injects_assets ia ON e.asset_id = ia.asset_id "
              + "WHERE e.asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "'",
      nativeQuery = true)
  List<Endpoint> findAllEndpointsForAtomicTestingsSimulationsAndScenarios();

  @Query(
      value =
          """
              SELECT DISTINCT a.asset_id AS id, a.asset_name AS label
              FROM assets a
              WHERE a.asset_id IN (
                  SELECT DISTINCT fl.finding_location_asset_id
                  FROM findings f
                  JOIN finding_locations fl ON fl.finding_location_id = f.finding_location_id
              ) AND (:name IS NULL OR LOWER(a.asset_name) LIKE LOWER(CONCAT('%', COALESCE(:name, ''), '%')));
              """,
      nativeQuery = true)
  List<Object[]> findAllByNameLinkedToFindings(@Param("name") String name, Pageable pageable);

  @Query(
      value =
          """
              SELECT DISTINCT a.asset_id AS id, a.asset_name AS label
              FROM assets a
              WHERE a.asset_id IN (
                  SELECT DISTINCT fl.finding_location_asset_id
                  FROM findings f
                  INNER JOIN finding_locations fl ON fl.finding_location_id = f.finding_location_id
                  INNER JOIN finding_occurrences fo ON fo.finding_occurrence_finding_id = f.finding_id
                  INNER JOIN injects i ON i.inject_id = fo.finding_occurrence_inject_id
                  LEFT JOIN scenarios_exercises se ON se.exercise_id = i.inject_exercise
                  WHERE (
                      i.inject_id = :sourceId
                      OR i.inject_exercise = :sourceId
                      OR se.scenario_id = :sourceId
                  )
                  AND fl.finding_location_asset_id != :sourceId
              )
              AND (:name IS NULL OR LOWER(a.asset_name) LIKE LOWER(CONCAT('%', COALESCE(:name, ''), '%')));
              """,
      nativeQuery = true)
  List<Object[]> findAllByNameLinkedToFindingsWithContext(
      @Param("sourceId") String sourceId, @Param("name") String name, Pageable pageable);

  // For testing purposes only
  @Modifying
  @Query(
      value = "UPDATE assets SET asset_created_at = :creationDate where asset_id = :id",
      nativeQuery = true)
  void setCreationDate(@Param("creationDate") Instant creationDate, @Param("id") String assetId);

  // For testing purposes only
  @Modifying
  @Query(
      value = "UPDATE assets SET asset_updated_at = :updateDate where asset_id = :id",
      nativeQuery = true)
  void setUpdateDate(@Param("updateDate") Instant updateDate, @Param("id") String assetId);

  // Replace Hibernate query by native query for perfs
  // Native query does the same as Hibernate query here because all "cascade" and other relations
  // are properly set in the database.
  // Returns the number of rows removed: a caller publishes follow-up events only for a deleted row.
  // Not named deleteById: the inherited CrudRepository method returns void and cannot be widened.
  // Removes a row of type Endpoint only: the assets table also holds the other asset types.
  @Modifying
  @Query(
      value =
          "DELETE FROM assets WHERE asset_id = :assetId AND asset_type = '"
              + AssetType.Values.ENDPOINT_TYPE
              + "'",
      nativeQuery = true)
  int deleteEndpointById(@Param("assetId") @NotBlank String assetId);

  List<Endpoint> findDistinctByInjectsScenarioId(String scenarioId);

  List<Endpoint> findDistinctByInjectsScenarioIdAndIdIn(String scenarioId, List<String> ids);

  List<Endpoint> findDistinctByInjectsExerciseId(String exerciseId);

  List<Endpoint> findDistinctByInjectsExerciseIdAndIdIn(String exerciseId, List<String> ids);

  Optional<Endpoint> findByIdAndTenantId(String id, String tenantId);

  /**
   * Takes a PostgreSQL transaction-scoped advisory lock keyed on {@code key} and returns once it is
   * held. {@code EndpointService} calls this before creating an endpoint that no lookup matched, so
   * two transactions creating the same host in a tenant serialise and the second one finds the
   * first one's endpoint. The lock auto-releases at commit or rollback and holds across API nodes.
   * Must run inside a transaction. Native because JPQL cannot call {@code pg_advisory_xact_lock};
   * it reads and writes no row.
   */
  @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked", nativeQuery = true)
  Integer lockEndpointCreation(@Param("key") long key);

  Optional<Endpoint> findByIdAndTenantIdIn(String id, Collection<String> tenantIds);
}

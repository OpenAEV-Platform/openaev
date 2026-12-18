package io.openaev.database.repository;

import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.raw.RawFindingIndexing;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface FindingRepository
    extends CrudRepository<Finding, String>, JpaSpecificationExecutor<Finding> {

  Optional<Finding> findByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  Optional<Finding> findByIdAndTenantIdIn(
      @NotNull String id, @NotNull Collection<String> tenantIds);

  boolean existsByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  List<Finding> findAllByIdInAndTenantId(@NotNull Collection<String> ids, @NotNull String tenantId);

  List<Finding> findAllByIdInAndTenantIdIn(
      @NotNull Collection<String> ids, @NotNull Collection<String> tenantIds);

  /** The findings whose pending re-test is the given inject. */
  List<Finding> findAllByRetestInjectIdAndTenantId(
      @NotNull String retestInjectId, @NotNull String tenantId);

  /**
   * The findings of a tenant in a status, of the given types, located on one of the given assets:
   * the candidates a recurring scan settles on the assets it observed.
   */
  @Query(
      "SELECT f FROM Finding f JOIN f.location l"
          + " WHERE f.tenant.id = :tenantId AND f.status = :status AND f.type IN :types"
          + " AND l.asset.id IN :assetIds")
  List<Finding> findAllByStatusAndTypeInAndAssetIdInAndTenantId(
      @NotNull @Param("status") FindingStatus status,
      @NotNull @Param("types") Collection<ContractOutputType> types,
      @NotNull @Param("assetIds") Collection<String> assetIds,
      @NotNull @Param("tenantId") String tenantId);

  // For testing purposes only
  @Query(
      "SELECT f FROM Finding f WHERE EXISTS"
          + " (SELECT 1 FROM FindingOccurrence o WHERE o.finding = f AND o.inject.id = :injectId)")
  List<Finding> findAllByInjectId(@NotNull @Param("injectId") final String injectId);

  /**
   * An inject's findings, scoped explicitly to a tenant, with their location fetch-joined. Used off
   * the request thread (the attack-path findings copy): the scope is a query predicate rather than
   * the incidental uniqueness of the inject id, and the fetch-join preloads the location so the
   * copy's per-finding {@code getAsset().getId()} reads the id from the asset proxy, with no N+1
   * read on a large run.
   */
  @Query(
      "SELECT f FROM Finding f LEFT JOIN FETCH f.location"
          + " WHERE f.tenant.id = :tenantId"
          + " AND EXISTS (SELECT 1 FROM FindingOccurrence o WHERE o.finding = f AND o.inject.id = :injectId)")
  List<Finding> findAllByInjectIdAndTenantId(
      @NotBlank @Param("injectId") String injectId, @NotBlank @Param("tenantId") String tenantId);

  /**
   * The type and cleartext value of the inject's findings recorded without an asset or a user,
   * scoped explicitly to a tenant, with the same occurrence predicate as {@link
   * #findAllByInjectIdAndTenantId}. The location predicate is in the query, so a large run loads
   * none of its located findings.
   */
  @Query(
      "SELECT f.type AS findingType, f.value AS findingValue FROM Finding f"
          + " LEFT JOIN f.location l"
          + " WHERE f.tenant.id = :tenantId AND l.asset IS NULL AND l.user IS NULL"
          + " AND EXISTS (SELECT 1 FROM FindingOccurrence o WHERE o.finding = f AND o.inject.id = :injectId)")
  List<UnlocatedFindingValue> findUnlocatedValuesByInjectIdAndTenantId(
      @NotBlank @Param("injectId") String injectId, @NotBlank @Param("tenantId") String tenantId);

  /** Projection for {@link #findUnlocatedValuesByInjectIdAndTenantId}. */
  interface UnlocatedFindingValue {
    ContractOutputType getFindingType();

    String getFindingValue();
  }

  /**
   * One of an inject's findings, scoped explicitly to a tenant, with its location fetch-joined.
   * Same shape as {@link #findAllByInjectIdAndTenantId} for the attack-path copy of a single
   * finding (a phishing credentials submission): the inject and tenant predicates keep the scope
   * explicit off the request thread.
   */
  @Query(
      "SELECT f FROM Finding f LEFT JOIN FETCH f.location"
          + " WHERE f.id = :findingId AND f.tenant.id = :tenantId"
          + " AND EXISTS (SELECT 1 FROM FindingOccurrence o WHERE o.finding = f AND o.inject.id = :injectId)")
  Optional<Finding> findByIdAndInjectIdAndTenantId(
      @NotBlank @Param("findingId") String findingId,
      @NotBlank @Param("injectId") String injectId,
      @NotBlank @Param("tenantId") String tenantId);

  // -- DISPLAYED VALUE CATCH-UP --
  //
  // During a rolling deploy, pods of the previous version insert findings without
  // finding_value_display. FindingValueDisplayBackfill fills them once, after the old pods are
  // gone, with these two queries, in TxCtx.allTenants().
  //
  // Native: a deliberate cross-tenant maintenance sweep on a column the entity never lets JPA write
  // directly. No side effect is lost: the search index and the stream already carry this masked
  // value, computed on the fly while the column was empty.

  /** Findings without a displayed value, after a primary key cursor, so a pass reads each once. */
  @Query(
      value =
          "SELECT f.finding_id AS id, f.finding_type AS type, f.finding_value AS value"
              + " FROM findings f WHERE f.finding_id > :afterId AND f.finding_value_display IS NULL"
              + " ORDER BY f.finding_id LIMIT :limit",
      nativeQuery = true)
  List<FindingWithoutValueDisplay> findWithoutValueDisplayAfter(
      @Param("afterId") String afterId, @Param("limit") int limit);

  /** Fills the displayed value of one finding, unless another writer filled it first. */
  @Modifying
  @Query(
      value =
          "UPDATE findings SET finding_value_display = :valueDisplay"
              + " WHERE finding_id = :findingId AND finding_value_display IS NULL",
      nativeQuery = true)
  int fillValueDisplay(
      @Param("findingId") String findingId, @Param("valueDisplay") String valueDisplay);

  /** Projection for {@link #findWithoutValueDisplayAfter}. */
  interface FindingWithoutValueDisplay {
    String getId();

    String getType();

    String getValue();
  }

  // One row PER FINDING: the injects, simulations, scenarios and fields of its occurrences are
  // aggregated. The page CTE takes the batch off the cursor index first, so the joins and the
  // GROUP BY only run on those findings: with the LIMIT after the GROUP BY, every batch of a
  // re-feed from epoch joined and aggregated every finding after the cursor.
  // Native: a CTE and array_agg. Read only, no side effect.
  @Query(
      value =
          "WITH page AS ("
              + "SELECT f.finding_id, f.finding_value, f.finding_value_display, f.finding_type,"
              + " f.finding_location_id, f.finding_created_at, f.finding_updated_at, f.tenant_id "
              + "FROM findings f "
              // Keyset resume on (updated_at, id): a batch whose LIMIT falls inside a group of
              // findings sharing one timestamp - an upsert stamps a whole transaction with now() -
              // resumes after its last id instead of skipping the rest of the group. A null id
              // (first round, grace-window cap) re-serves the boundary group, idempotently.
              + "WHERE (f.finding_updated_at > :from OR (f.finding_updated_at = :from"
              + " AND (CAST(:fromId AS text) IS NULL OR f.finding_id > CAST(:fromId AS text)))) "
              + "ORDER BY f.finding_updated_at, f.finding_id LIMIT :limit) "
              + "SELECT p.finding_id, p.finding_value, p.finding_value_display, p.finding_type,"
              + " array_agg(DISTINCT fo.finding_occurrence_field)"
              + " FILTER ( WHERE fo.finding_occurrence_field IS NOT NULL ) AS finding_fields,"
              + " array_agg(DISTINCT fo.finding_occurrence_inject_id)"
              + " FILTER ( WHERE fo.finding_occurrence_inject_id IS NOT NULL ) AS inject_ids,"
              + " array_agg(DISTINCT i.inject_exercise)"
              + " FILTER ( WHERE i.inject_exercise IS NOT NULL ) AS simulation_ids,"
              + " array_agg(DISTINCT se.scenario_id)"
              + " FILTER ( WHERE se.scenario_id IS NOT NULL ) AS scenario_ids,"
              + " fl.finding_location_asset_id, fl.finding_location_user_id,"
              + " p.finding_created_at, p.finding_updated_at, p.tenant_id "
              + "FROM page p "
              + "LEFT JOIN finding_occurrences fo ON fo.finding_occurrence_finding_id = p.finding_id "
              + "LEFT JOIN injects i ON i.inject_id = fo.finding_occurrence_inject_id "
              + "LEFT JOIN scenarios_exercises se ON i.inject_exercise = se.exercise_id "
              + "LEFT JOIN finding_locations fl ON fl.finding_location_id = p.finding_location_id "
              // Every non-aggregated projected column, not just the id: page is a CTE, not a base
              // table, so PostgreSQL cannot infer that the other columns depend on the id.
              + "GROUP BY p.finding_id, p.finding_value, p.finding_value_display, p.finding_type,"
              + " fl.finding_location_asset_id, fl.finding_location_user_id,"
              + " p.finding_created_at, p.finding_updated_at, p.tenant_id "
              + "ORDER BY p.finding_updated_at, p.finding_id;",
      nativeQuery = true)
  List<RawFindingIndexing> findForIndexing(
      @Param("from") Instant from, @Param("fromId") String fromId, @Param("limit") int limit);

  // -- COUNTERPART FACTS (the key facts another XTM product shows next to its pivot) --

  /** Findings recorded on each of the given assets, one row per asset holding at least one. */
  @Query(
      "SELECT a.id AS objectKey, COUNT(f.id) AS findings, 0L AS assets"
          + " FROM Finding f JOIN f.location.asset a WHERE a.id IN :assetIds GROUP BY a.id")
  List<FindingCountRow> countFindingsByAssetIdIn(@Param("assetIds") Collection<String> assetIds);

  /**
   * CVE findings whose displayed value is one of the given upper-case CVE ids, with the number of
   * assets they were found on; one row per id found. The identity of a CVE finding is its
   * upper-cased id and its location, so an asset holds at most one finding per id. Reads the
   * displayed value, never the cleartext one (ADR-017): a CVE id is displayed as stored.
   */
  @Query(
      "SELECT UPPER(f.valueDisplay) AS objectKey, COUNT(f.id) AS findings,"
          + " COUNT(l.asset.id) AS assets FROM Finding f LEFT JOIN f.location l"
          + " WHERE f.type = io.openaev.database.model.ContractOutputType.CVE"
          + " AND UPPER(f.valueDisplay) IN :cveIds"
          + " GROUP BY UPPER(f.valueDisplay)")
  List<FindingCountRow> countCveFindingsByIdIn(@Param("cveIds") Collection<String> cveIds);

  interface FindingCountRow {
    String getObjectKey();

    long getFindings();

    long getAssets();
  }
}

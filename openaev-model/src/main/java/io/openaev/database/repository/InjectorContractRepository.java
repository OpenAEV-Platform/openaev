package io.openaev.database.repository;

import io.openaev.database.model.*;
import io.openaev.database.model.attackpath.projection.AttackPathInjectorPatternRow;
import io.openaev.database.raw.RawContractTenant;
import io.openaev.database.raw.RawInjectorsContracts;
import io.openaev.database.raw.RawPayloadRelatedIds;
import jakarta.persistence.LockModeType;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Repository interface for {@link InjectorContract} entities.
 *
 * <p>This repository provides data access operations for injector contracts, which define the
 * capabilities and parameters of attack simulation injectors. It supports:
 *
 * <ul>
 *   <li>CRUD operations via {@link CrudRepository}
 *   <li>Dynamic filtering via {@link JpaSpecificationExecutor}
 *   <li>Custom queries for contract lookup by various criteria
 *   <li>Access-controlled queries respecting user grants
 * </ul>
 *
 * @see InjectorContract
 * @see Injector
 */
@Repository
public interface InjectorContractRepository
    extends CrudRepository<InjectorContract, InjectorContractId>,
        JpaSpecificationExecutor<InjectorContract> {

  // -- ALL CONTRACTS --

  /**
   * Retrieves all injector contracts with their associated attack pattern external IDs.
   *
   * <p>Returns a lightweight projection containing only the contract ID and aggregated attack
   * pattern IDs for efficient bulk operations.
   *
   * <p>The mapping join carries {@code tenant_id}: a contract id is not unique on its own (the
   * primary key is {@code (injector_contract_id, tenant_id)} and every tenant registers the same
   * built-in declarations), so joining on the id alone aggregates another tenant's mappings into
   * this tenant's contract.
   *
   * <p>No tenant predicate: the statement inspector scopes {@code injectors_contracts} to the
   * request's tenant scope (the path tenant, or the selector of {@code X-Tenant-Ids} on the
   * non-prefixed route). The projection carries no tenant, so a scope spanning several tenants
   * answers one row per contract id: its attack patterns are the union of the mappings of every
   * copy in the scope, each copy joined to its own tenant's mappings only.
   *
   * @return list of raw injector contract projections
   */
  @Query(
      value =
          "SELECT injcon.injector_contract_id, "
              + "array_remove(array_agg(DISTINCT attpatt.attack_pattern_external_id), NULL) AS injector_contract_attack_patterns_external_id "
              + "FROM injectors_contracts injcon "
              + "LEFT JOIN injectors_contracts_attack_patterns injconatt "
              + "  ON injcon.injector_contract_id = injconatt.injector_contract_id "
              + "  AND injcon.tenant_id = injconatt.tenant_id "
              + "LEFT JOIN attack_patterns attpatt ON injconatt.attack_pattern_id = attpatt.attack_pattern_id "
              + "GROUP BY injcon.injector_contract_id",
      nativeQuery = true)
  List<RawInjectorsContracts> getAllRawInjectorsContracts();

  /**
   * Retrieves the injector contracts a specific user may see, decided per row in the tenant of the
   * row: a contract id repeats across tenants, so a copy is visible on rights held in its own
   * tenant.
   *
   * <p>A copy is visible when a role of one of the user's groups of the copy's tenant holds {@code
   * ACCESS_THREAT_ARSENALS} or {@code BYPASS} (a platform group does not count), or when a
   * THREAT_ARSENAL grant on the contract id or on its payload identity comes from a group of the
   * copy's tenant or from a platform group.
   *
   * <p>Same tenant-carrying mapping join and one row per contract id as {@link
   * #getAllRawInjectorsContracts()}; only the visible copies contribute their attack patterns.
   *
   * @param userId the ID of the user to check access for
   * @return list of raw injector contract projections the user may see
   */
  default List<RawInjectorsContracts> getAllRawInjectorsContractsVisible(String userId) {
    return getAllRawInjectorsContractsVisible(userId, ResourceType.THREAT_ARSENAL.name());
  }

  // Native: array_agg over the attack pattern mapping; a read, no session side effect lost.
  @Query(
      value =
          "SELECT injcon.injector_contract_id, "
              + "array_remove(array_agg(DISTINCT attpatt.attack_pattern_external_id), NULL) AS injector_contract_attack_patterns_external_id "
              + "FROM injectors_contracts injcon "
              + "LEFT JOIN injectors_contracts_attack_patterns injconatt "
              + "  ON injcon.injector_contract_id = injconatt.injector_contract_id "
              + "  AND injcon.tenant_id = injconatt.tenant_id "
              + "LEFT JOIN attack_patterns attpatt ON injconatt.attack_pattern_id = attpatt.attack_pattern_id "
              + "LEFT JOIN payloads p ON p.payload_id = injcon.injector_contract_payload "
              + "  AND p.tenant_id = injcon.tenant_id "
              + "WHERE EXISTS ( "
              + "  SELECT 1 FROM users_groups ug "
              + "  INNER JOIN groups g ON ug.group_id = g.group_id "
              + "  INNER JOIN groups_roles gro ON gro.group_id = g.group_id "
              + "  INNER JOIN roles_capabilities rc ON rc.role_id = gro.role_id "
              + "  WHERE ug.user_id = :userId "
              + "  AND g.tenant_id = injcon.tenant_id "
              + "  AND rc.capability IN ('ACCESS_THREAT_ARSENALS', 'BYPASS') "
              + ") OR EXISTS ( "
              + "  SELECT 1 FROM users u "
              + "  INNER JOIN users_groups ug ON u.user_id = ug.user_id "
              + "  INNER JOIN groups g ON ug.group_id = g.group_id "
              + "  INNER JOIN grants gr ON g.group_id = gr.grant_group "
              + "  WHERE u.user_id = :userId "
              + "  AND gr.grant_resource IN (injcon.injector_contract_id, p.payload_identity) "
              + "  AND gr.grant_resource_type = :resourceType "
              + "  AND (g.tenant_id IS NULL OR g.tenant_id = injcon.tenant_id) "
              + ") "
              + "GROUP BY injcon.injector_contract_id",
      nativeQuery = true)
  List<RawInjectorsContracts> getAllRawInjectorsContractsVisible(
      @Param("userId") String userId, @Param("resourceType") String resourceType);

  // -- ONE CONTRACT --

  @NotNull
  @Query("SELECT ic FROM InjectorContract ic WHERE ic.compositeId.id = :id")
  Optional<InjectorContract> findById(@Param("id") @NotNull String id);

  /**
   * Tenant-scoped counterpart of {@link #findById(String)}: the composite PK is (tenant_id, id), so
   * a bare-id lookup can match another tenant's contract (or throw on duplicate ids across tenants
   * when the Hibernate tenant filter is not enabled). Use for user-supplied ids (e.g. imports).
   */
  @NotNull
  @Query(
      "SELECT ic FROM InjectorContract ic WHERE ic.compositeId.id = :id AND ic.compositeId.tenantId = :tenantId")
  Optional<InjectorContract> findByContractIdAndTenant(
      @Param("id") @NotNull String id, @Param("tenantId") @NotNull String tenantId);

  @NotNull
  @Query(
      "SELECT ic FROM InjectorContract ic WHERE ic.compositeId.id = :id OR ic.externalId = :externalId")
  Optional<InjectorContract> findByIdOrExternalId(
      @Param("id") String id, @Param("externalId") String externalId);

  /**
   * Tenant-scoped counterpart of {@link #findByIdOrExternalId}: a caller resolving a contract for a
   * parent row it already holds (an exercise, a scenario) must stay in that parent's tenant
   * regardless of the request's own scope, since a built-in contract id repeats across tenants
   * (#8485) and the ambient scope can legitimately span several.
   */
  @NotNull
  @Query(
      "SELECT ic FROM InjectorContract ic WHERE (ic.compositeId.id = :id OR ic.externalId ="
          + " :externalId) AND ic.compositeId.tenantId = :tenantId")
  Optional<InjectorContract> findByIdOrExternalIdAndTenant(
      @Param("id") String id,
      @Param("externalId") String externalId,
      @Param("tenantId") @NotNull String tenantId);

  /**
   * Batched form of {@link #findByIdOrExternalIdAndTenant}: every contract of the tenant whose id
   * OR external id is in the set.
   */
  @Query(
      "SELECT ic FROM InjectorContract ic WHERE (ic.compositeId.id IN :ids OR ic.externalId IN :ids)"
          + " AND ic.compositeId.tenantId = :tenantId")
  List<InjectorContract> findAllByIdOrExternalIdInAndTenant(
      @Param("ids") Collection<String> ids, @Param("tenantId") @NotNull String tenantId);

  @Query(
      "SELECT COUNT(ic) > 0 FROM InjectorContract ic WHERE ic.compositeId.id = :id AND ic.compositeId.tenantId = :tenantId")
  boolean existsByContractIdAndTenant(
      @Param("id") @NotNull String id, @Param("tenantId") @NotNull String tenantId);

  /**
   * Existence check taken under a pessimistic share lock ({@code SELECT ... FOR SHARE} on
   * Postgres), used at chaining step authoring time to serialize with the contract-delete
   * transaction (#7418).
   *
   * <p>A chaining step references its injector contract only through the JSON snapshot in {@code
   * step_data} - there is no foreign key for a database cascade to act on - so nothing otherwise
   * stops a stale (or racing) client from authoring a step against a contract that is being
   * deleted, recreating the ghost-step state that {@code ChainingStepCleanupService} (#7413)
   * sweeps. FOR SHARE makes the two transactions serialize: if the delete committed first the row
   * is gone and authoring is rejected; if authoring takes the lock first, the delete (and its #7413
   * sweep) waits for authoring to commit and then sees the newly created step.
   *
   * <p>Deliberately a scalar id projection, not an entity select: {@link InjectorContract} eagerly
   * loads several collections, and a {@code SELECT ic ... FOR SHARE} would outer-join them and fail
   * on Postgres ("FOR SHARE cannot be applied to the nullable side of an outer join"). Projecting a
   * single column keeps the locking query on the {@code injectors_contracts} row alone. The query
   * names the tenant in the composite key because the default contracts share their ids across
   * every tenant; {@code injectors_contracts} is tenant-active, so the statement inspector also
   * scopes the read to the transaction's tenant scope.
   *
   * @param id the injector contract id referenced by the step being authored
   * @param tenantId the tenant of the simulation or scenario the step is authored in
   * @return the contract id if it exists in the tenant, empty otherwise
   */
  @Lock(LockModeType.PESSIMISTIC_READ)
  @Query(
      "SELECT ic.compositeId.id FROM InjectorContract ic WHERE ic.compositeId.id = :id AND ic.compositeId.tenantId = :tenantId")
  Optional<String> lockContractIdForAuthoring(
      @Param("id") @NotNull String id, @Param("tenantId") @NotNull String tenantId);

  // -- PAYLOAD --

  @Query(
      "SELECT ic FROM InjectorContract ic WHERE ic.compositeId.tenantId = :tenantId"
          + " AND ic.payload.id IN :payloadIds")
  List<InjectorContract> findAllByTenantIdAndPayloadIdIn(
      @Param("tenantId") @NotNull String tenantId,
      @Param("payloadIds") Collection<String> payloadIds);

  @NotNull
  Optional<InjectorContract> findInjectorContractByPayload(@NotNull Payload payload);

  @Query(
      "SELECT COUNT(ic) > 0 FROM InjectorContract ic WHERE ic.payload.identity.id = :id"
          + " AND ic.compositeId.tenantId = :tenantId")
  boolean existsByPayloadIdentityIdAndTenant(
      @Param("id") @NotNull String id, @Param("tenantId") @NotNull String tenantId);

  @Query(
      "SELECT c.compositeId.id FROM InjectorContract c"
          + " WHERE c.compositeId.id IN :contractIds AND c.compositeId.tenantId = :tenantId"
          + " AND c.payload IS NOT NULL"
          + " AND EXISTS (SELECT 1 FROM Inject i WHERE i.injectorContract = c)")
  Set<String> findIdsInUse(
      @Param("contractIds") Collection<String> contractIds,
      @Param("tenantId") @NotNull String tenantId);

  @Query(
      value =
          """
      SELECT ic.injector_contract_payload AS payload_id,
             COALESCE(ap.attack_pattern_ids, ARRAY[]::text[]) AS attack_pattern_ids,
             COALESCE(d.domain_ids, ARRAY[]::text[]) AS domain_ids,
             COALESCE(t.tag_ids, ARRAY[]::text[]) AS tag_ids
      FROM injectors_contracts ic
      LEFT JOIN LATERAL (
          SELECT array_remove(array_agg(icap.attack_pattern_id), NULL) AS attack_pattern_ids
          FROM injectors_contracts_attack_patterns icap
          WHERE icap.injector_contract_id = ic.injector_contract_id
            AND icap.tenant_id = ic.tenant_id
      ) ap ON true
      LEFT JOIN LATERAL (
          SELECT array_remove(array_agg(icd.domain_id), NULL) AS domain_ids
          FROM injectors_contracts_domains icd
          WHERE icd.injector_contract_id = ic.injector_contract_id
            AND icd.tenant_id = ic.tenant_id
      ) d ON true
      LEFT JOIN LATERAL (
          SELECT array_remove(array_agg(ict.tag_id), NULL) AS tag_ids
          FROM injector_contract_tags ict
          WHERE ict.injector_contract_id = ic.injector_contract_id
            AND ict.tenant_id = ic.tenant_id
      ) t ON true
      WHERE ic.injector_contract_payload = :payloadId
      """,
      nativeQuery = true)
  Optional<RawPayloadRelatedIds> findRelatedIdsByPayloadId(@Param("payloadId") String payloadId);

  /**
   * Returns the (injector_contract_id, tenant_id) pair of every contract row backed by the given
   * payload that the transaction's tenant scope can read. Deleting a payload cascades to its
   * contracts at the database level ({@code injector_contract_payload ... ON DELETE CASCADE}), so
   * the payload-delete path must resolve these pairs BEFORE the delete to cascade-clean the
   * chaining steps that reference the doomed contracts (the step -> contract link lives only inside
   * {@code step_data}, with no FK to cascade on).
   *
   * <p>Scoped like any other read once {@code injectors_contracts} is tenant-isolated, so it
   * returns the contracts of the tenants in scope, normally the payload's own: {@code
   * injector_contract_payload_unique} allows one contract per payload per tenant. A contract of
   * another tenant referencing the same payload is a cross-tenant link the schema does not forbid
   * yet; the database cascade still removes it, but its chaining steps are not swept. The caller
   * sweeps each returned tenant separately; the sweep itself stays strictly tenant-scoped per pair.
   *
   * @param payloadId the payload whose contract rows are enumerated
   * @return one (contract id, tenant id) pair per contract row referencing the payload
   */
  @Query(
      value =
          "SELECT ic.injector_contract_id AS injector_contract_id, ic.tenant_id AS tenant_id FROM injectors_contracts ic WHERE ic.injector_contract_payload = :payloadId",
      nativeQuery = true)
  List<RawContractTenant> findContractTenantPairsByPayloadId(@Param("payloadId") String payloadId);

  // -- INJECTOR --

  @NotNull
  @Query("SELECT ic FROM InjectorContract ic JOIN ic.injectorLinks l WHERE l.injector = :injector")
  List<InjectorContract> findByInjectorsContaining(@NotNull @Param("injector") Injector injector);

  /**
   * Returns the ids of payload-bearing contracts that are not linked to any injector, scoped to a
   * tenant. Starter-pack imports create such orphan contracts before any payload-supporting
   * injector is registered (fresh platform); the payload injector adopts them on registration.
   */
  @Query(
      "SELECT ic.compositeId.id FROM InjectorContract ic "
          + "WHERE ic.compositeId.tenantId = :tenantId "
          + "AND ic.payload IS NOT NULL "
          + "AND ic.injectorLinks IS EMPTY")
  List<String> findContractIdsWithPayloadAndNoInjector(@Param("tenantId") String tenantId);

  /**
   * Returns the non-custom contracts that have neither a payload nor any injector link, scoped to a
   * tenant. A (now fixed) regression in the starter-pack import persisted payload contracts without
   * their payload reference on fresh platforms; those broken contracts are repaired by the {@code
   * V20260725_Fix_starter_pack_payload_contracts} runtime migration. Static injector contracts
   * imported before their injector registers (e.g. nmap/nuclei) also match this query; the
   * migration leaves them untouched because no orphan payload exists for them.
   */
  @Query(
      "SELECT ic FROM InjectorContract ic "
          + "WHERE ic.compositeId.tenantId = :tenantId "
          + "AND ic.payload IS NULL "
          + "AND (ic.custom IS NULL OR ic.custom = false) "
          + "AND ic.injectorLinks IS EMPTY")
  List<InjectorContract> findContractsWithoutPayloadAndInjector(@Param("tenantId") String tenantId);

  /**
   * Associates an injector contract to all injectors matching the given criteria, skipping those
   * that already have the contract assigned.
   *
   * <p>This method executes a native SQL {@code INSERT} that targets the {@code
   * injectors_injector_contracts} join table. For each injector belonging to the specified tenant
   * and matching the {@code payloads} flag, a new row is inserted only if no association with the
   * given contract already exists (idempotent by design).
   *
   * @param injectorIds the identifier of the injectors who should be considered.
   * @param contractId the identifier of the injector contract to associate with the matching
   *     injectors.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      value =
          """
          INSERT INTO injectors_injector_contracts (injector_id, injector_contract_id, tenant_id)
          SELECT i.injector_id, :contractId, ic_ref.tenant_id
          FROM injectors i
          JOIN injectors_contracts ic_ref ON ic_ref.injector_contract_id = :contractId AND ic_ref.tenant_id = i.tenant_id
          WHERE i.injector_id IN (:injectorIds)
          AND NOT EXISTS (
            SELECT 1 FROM injectors_injector_contracts ic
            WHERE ic.injector_id = i.injector_id
            AND ic.injector_contract_id = :contractId
            AND ic.tenant_id = i.tenant_id
          )
        """,
      nativeQuery = true)
  void addContractToPayloadsInjectors(
      @Param("injectorIds") Set<String> injectorIds, @Param("contractId") String contractId);

  // -- SIMULATION --

  /**
   * Retrieves the distinct platforms declared by the injector contracts used in an exercise.
   *
   * @param exerciseId the ID of the exercise
   * @return list of distinct platform arrays, one per contract
   */
  @Query(
      "SELECT DISTINCT ic.platforms FROM Inject i JOIN i.injectorContract ic"
          + " WHERE i.exercise.id = :exerciseId"
          + " AND ic.platforms IS NOT NULL")
  List<Endpoint.PLATFORM_TYPE[]> findDistinctPlatformsByExerciseId(
      @Param("exerciseId") String exerciseId);

  // -- ATTACK PATTERNS AND VULNERABILITIES --

  /**
   * Batched ATT&CK techniques for the attack-path injector nodes: one flat query returning the
   * (contract external id, pattern) pairs for a set of contracts. A flat projection, not the
   * entity, so it never pulls the contract's other eager collections into secondary selects. Read
   * in one tenant: an external id repeats across tenants, and each copy carries its own techniques.
   */
  @Query(
      "SELECT new io.openaev.database.model.attackpath.projection.AttackPathInjectorPatternRow("
          + "ic.externalId, ap.externalId, ap.name) "
          + "FROM InjectorContract ic JOIN ic.attackPatterns ap "
          + "WHERE ic.externalId IN :externalIds AND ic.compositeId.tenantId = :tenantId")
  List<AttackPathInjectorPatternRow> findInjectorAttackPatternsByExternalIdInAndTenant(
      @Param("externalIds") Collection<String> externalIds,
      @Param("tenantId") @NotNull String tenantId);

  // Automatic selection (security coverage): only the latest approved, non-revoked version of an
  // installed payload, or no payload, filtered before the per-vulnerability cut so neither a
  // non-approved nor an older approved version takes the place of the version that runs (like the
  // attack-pattern search of InjectorContractRepositoryHelper).
  @Query(
      value =
          """
        SELECT *
        FROM (
            SELECT ic.*,
                   ROW_NUMBER() OVER (
                       PARTITION BY vulnerability.vulnerability_external_id
                       ORDER BY ic.injector_contract_updated_at DESC
                   ) AS rn
            FROM injectors_contracts ic
            JOIN injectors_contracts_vulnerabilities icv
              ON ic.injector_contract_id = icv.injector_contract_id
              AND ic.tenant_id = icv.tenant_id
            JOIN vulnerabilities vulnerability
              ON icv.vulnerability_id = vulnerability.vulnerability_id
            LEFT JOIN payloads p
              ON p.payload_id = ic.injector_contract_payload AND p.tenant_id = ic.tenant_id
            LEFT JOIN payload_identities pi
              ON pi.payload_identity_id = p.payload_identity
            WHERE LOWER(vulnerability.vulnerability_external_id) IN (:externalIds)
              AND ic.tenant_id = :tenantId
              AND (p.payload_id IS NULL
                   OR (p.payload_approval_status = 'APPROVED'
                       AND (pi.payload_identity_repository IS NULL
                            OR pi.payload_identity_latest_version IS NOT NULL)
                       AND NOT EXISTS (
                         SELECT 1 FROM payload_revocations r WHERE r.payload_id = p.payload_id)
                       AND NOT EXISTS (
                         SELECT 1 FROM payloads newer
                         WHERE newer.payload_identity = p.payload_identity
                           AND newer.tenant_id = p.tenant_id
                           AND newer.payload_approval_status = 'APPROVED'
                           AND newer.payload_created_at > p.payload_created_at
                           AND NOT EXISTS (
                             SELECT 1 FROM payload_revocations nr
                             WHERE nr.payload_id = newer.payload_id))))
        ) ranked
        WHERE ranked.rn <= :contractsPerVulnerability
        """,
      nativeQuery = true)
  Set<InjectorContract> findInjectorContractsByVulnerabilityIdIn(
      @Param("externalIds") Set<String> externalIds,
      @Param("contractsPerVulnerability") Integer contractsPerVulnerability,
      @Param("tenantId") @NotNull String tenantId);

  // -- DELETION --

  @Modifying
  @Query("DELETE FROM InjectorContract ic WHERE ic.compositeId.id IN :ids")
  void deleteAllById(@Param("ids") @NotNull List<String> ids);

  /**
   * Deletes injector contracts by their IDs scoped to a specific tenant.
   *
   * <p>Uses a native query intentionally to bypass Hibernate's SQM DELETE machinery ({@code
   * SqmMutationStrategyHelper.cleanUpCollectionTables}), which triggers an auto-flush
   * mid-execution. That auto-flush batches UPDATEs for dirty {@link InjectorContract} entities and
   * — due to a Hibernate 6.x behaviour with {@code @EmbeddedId} fields marked {@code updatable =
   * false} — can generate an UPDATE WHERE clause that omits {@code tenant_id}, matching multiple
   * rows and throwing {@code BatchedTooManyRowsAffectedException}.
   *
   * <p>The native DELETE avoids that path entirely; join-table rows are cleaned up automatically
   * via the database {@code ON DELETE CASCADE} constraints.
   */
  @Modifying
  @Query(
      value =
          "DELETE FROM injectors_contracts"
              + " WHERE (injector_contract_id, tenant_id)"
              + " IN (SELECT unnest(CAST(:ids AS text[])), CAST(:tenantId AS text))",
      nativeQuery = true)
  void deleteAllByIdAndTenantId(
      @Param("ids") @NotNull String[] ids, @Param("tenantId") @NotNull String tenantId);
}

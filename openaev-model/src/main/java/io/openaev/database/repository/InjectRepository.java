package io.openaev.database.repository;

import static io.openaev.database.model.DnsResolution.DNS_RESOLUTION_TYPE;
import static io.openaev.database.model.FileDrop.FILE_DROP_TYPE;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.CollectExecutionStatus;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExerciseStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.raw.RawActionUsageCount;
import io.openaev.database.raw.RawInject;
import io.openaev.database.raw.RawInjectIndexing;
import io.openaev.database.raw.RawScenarioUsageCount;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

/**
 * Repository interface for {@link Inject} entities.
 *
 * <p>This repository provides comprehensive data access operations for injects, which represent
 * individual attack simulation steps within exercises and scenarios. It supports:
 *
 * <ul>
 *   <li>Standard CRUD operations via {@link JpaRepository}
 *   <li>Dynamic filtering via {@link JpaSpecificationExecutor}
 *   <li>Statistical queries via {@link StatisticRepository}
 *   <li>Complex queries for inject retrieval with relationships
 *   <li>Search engine indexing support
 *   <li>Import/export operations
 *   <li>Team and asset management operations
 * </ul>
 *
 * @see Inject
 * @see io.openaev.database.model.Exercise
 * @see io.openaev.database.model.Scenario
 */
@Repository
public interface InjectRepository
    extends JpaRepository<Inject, String>, JpaSpecificationExecutor<Inject>, StatisticRepository {

  @NotNull
  Optional<Inject> findById(@NotNull String id);

  @NotNull
  Optional<Inject> findWithStatusById(@NotNull String id);

  Optional<Inject> findByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  /**
   * The inject's id and its tenant, and nothing else. For the one read that has to cross every
   * tenant because its input carries no tenant: an inbound email routed by the inject id in its
   * footer. Loading the entity there would pull its associations across the tenant boundary to
   * answer a question about two columns.
   */
  @Query("select i.id as id, i.tenant.id as tenantId from Inject i where i.id = :id")
  Optional<InjectTenantRef> findTenantRefById(@Param("id") @NotNull String id);

  /**
   * The id and tenant of each inject of a running simulation that still collects but has nothing
   * left to collect: no expectation has a result row without a result text inside its collection
   * window. Only the two columns are read, so the polling job never loads the inject graph of the
   * injects that keep collecting.
   */
  @Query(
      "select i.id as id, i.tenant.id as tenantId from Inject i join i.status s"
          + " where s.name in :executedStatuses"
          + " and i.collectExecutionStatus = :collecting"
          + " and i.exercise.status = :running"
          + " and not exists (select 1 from InjectExpectation e join e.results r"
          + "   where e.inject.id = i.id"
          + "   and (r.result is null or trim(r.result) = '')"
          + "   and (e.expirationTime is null or e.createdAt is null"
          + "     or e.createdAt + (e.expirationTime) second >= current_timestamp))")
  List<InjectTenantRef> findTenantRefsOfFinishedCollections(
      @Param("executedStatuses") Collection<ExecutionStatus> executedStatuses,
      @Param("collecting") CollectExecutionStatus collecting,
      @Param("running") ExerciseStatus running);

  /**
   * The id of the user whose launch gates this inject's dispatch: the simulation's launcher for a
   * simulation inject, the inject's own launcher otherwise (atomic testing). Read from the database
   * by ids, so a caller holding an inject loaded by an earlier transaction never has to initialise
   * its lazy simulation or launcher. Empty when there is no launcher.
   */
  @Query(
      "select case when e.id is not null then el.id else il.id end from Inject i"
          + " left join i.exercise e left join e.launchedBy el left join i.launchedBy il"
          + " where i.id = :injectId")
  Optional<String> findLauncherId(@Param("injectId") @NotNull String injectId);

  /** Projection of {@link #findContentsByIds(Collection)}. */
  interface InjectContent {
    String getId();

    ObjectNode getContent();

    Instant getUpdatedAt();
  }

  /** The injects among the given ids that belong to the given tenant. */
  @NotNull
  List<Inject> findAllByIdInAndTenantId(@NotNull Collection<String> ids, @NotNull String tenantId);

  /**
   * The injects among the given ids that belong to the given tenant. Refuses a null id list, as
   * {@code findAllById} does.
   */
  @NotNull
  default List<Inject> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  /** The content of the given injects, without loading their associations. */
  @Query(
      "SELECT i.id AS id, i.content AS content, i.updatedAt AS updatedAt FROM Inject i"
          + " WHERE i.id IN :ids")
  List<InjectContent> findContentsByIds(@Param("ids") Collection<String> ids);

  /** An inject's id, content and the id of its injector contract, null when it has none. */
  interface InjectContractRef {
    String getId();

    ObjectNode getContent();

    String getContractId();
  }

  /** A simulation inject's id and the id of the scenario inject it was copied from. */
  interface ScenarioInjectLink {
    String getId();

    String getScenarioInjectId();
  }

  /** The raw content of an injector contract. */
  interface ContractContent {
    String getId();

    String getContent();
  }

  /** Projection of {@link #findTenantRefById(String)}. */
  interface InjectTenantRef {
    String getId();

    String getTenantId();
  }

  /**
   * Updates only an inject's {@code updated_at} timestamp, through Hibernate so the tenant
   * statement inspector covers it (a previous raw-JDBC helper bypassed it). Returns the number of
   * rows updated.
   */
  @Modifying
  @Query("UPDATE Inject i SET i.updatedAt = :updatedAt WHERE i.id = :id")
  @Transactional
  int updateUpdatedAt(@Param("id") @NotNull String id, @Param("updatedAt") Instant updatedAt);

  /**
   * Updates only an inject's content and {@code updated_at}, through Hibernate like {@link
   * #updateUpdatedAt} so the tenant statement inspector covers it. Unlike a save of the detached
   * entity, it never merges the inject's associations (asset groups, teams, tags...): a dangling
   * association row cannot fail a content-only change such as an expectations realignment (#8645).
   * Returns the number of rows updated.
   */
  @Modifying
  @Query("UPDATE Inject i SET i.content = :content, i.updatedAt = :updatedAt WHERE i.id = :id")
  @Transactional
  int updateContent(
      @Param("id") @NotNull String id,
      @Param("content") ObjectNode content,
      @Param("updatedAt") Instant updatedAt);

  /**
   * {@link #updateContent} only while the inject's {@code updated_at} is still {@code
   * readUpdatedAt}: every save of the inject moves it, so a content computed from an earlier read
   * never overwrites a newer edit. Returns 0 when the inject was saved since.
   */
  @Modifying
  @Query(
      "UPDATE Inject i SET i.content = :content, i.updatedAt = :updatedAt"
          + " WHERE i.id = :id AND i.updatedAt = :readUpdatedAt")
  @Transactional
  int updateContentIfNotSavedSince(
      @Param("id") @NotNull String id,
      @Param("content") ObjectNode content,
      @Param("readUpdatedAt") @NotNull Instant readUpdatedAt,
      @Param("updatedAt") Instant updatedAt);

  /**
   * Resolves the owning tenant of each given inject in one query. {@code injects} is an active
   * table, so the read is narrowed to the current tenant scope like any other: an inject outside it
   * is absent from the result, exactly like an unknown one. A caller that must resolve owners
   * across tenants, such as a background consumer grouping a mixed batch, runs it under {@code
   * TxCtx.allTenants()}. Each row is {@code [inject_id, tenant_id]}.
   */
  @Query(
      value = "SELECT i.inject_id, i.tenant_id FROM injects i WHERE i.inject_id IN :injectIds",
      nativeQuery = true)
  List<Object[]> findTenantIdsByInjectIds(@Param("injectIds") Collection<String> injectIds);

  // -- SIMULATION --

  /**
   * Count of a simulation's injects still progressing through execution (status in the given
   * in-flight set: QUEUING / PENDING / EXECUTING). Zero means nothing is in flight - no step whose
   * result the orchestrator could still be legitimately awaiting. Used by the autonomous idle/stall
   * watchdog to exempt a silent-but-legitimate {@code await_finding} park (a slow step is still
   * running) from being settled. An inject with no status row yet (DRAFT / never launched) is
   * deliberately not counted: the inner join on {@code status} drops it, and it is not in flight so
   * it cannot justify the orchestrator's silence.
   */
  @Query(
      "SELECT COUNT(i) FROM Inject i WHERE i.exercise.id = :exerciseId "
          + "AND i.status.name IN :statuses")
  long countByExerciseIdAndStatusNameIn(
      @Param("exerciseId") String exerciseId,
      @Param("statuses") Collection<ExecutionStatus> statuses);

  List<Inject> findByExerciseId(@NotNull String exerciseId);

  /**
   * The content and contract id of every inject of a simulation, without loading the injects: an
   * inject entity eagerly pulls its contract, status, execution traces, expectations and more.
   */
  @Query(
      "SELECT i.id AS id, i.content AS content, ic.compositeId.id AS contractId"
          + " FROM Inject i"
          + " LEFT JOIN i.injectorContract ic WHERE i.exercise.id = :exerciseId")
  List<InjectContractRef> findContractRefsByExerciseId(
      @Param("exerciseId") @NotNull String exerciseId);

  /** The injects of a simulation copied from a scenario inject, with the id of that inject. */
  @Query(
      "SELECT i.id AS id, i.scenarioInjectId AS scenarioInjectId FROM Inject i"
          + " WHERE i.exercise.id = :exerciseId AND i.scenarioInjectId IS NOT NULL")
  List<ScenarioInjectLink> findScenarioInjectLinksByExerciseId(
      @Param("exerciseId") @NotNull String exerciseId);

  /**
   * The content of each distinct contract used by the injects of a simulation, once per contract.
   * The contract is matched on its whole key: a contract id repeats across tenants.
   */
  @Query(
      "SELECT ic.compositeId.id AS id, ic.content AS content FROM InjectorContract ic"
          + " WHERE EXISTS (SELECT 1 FROM Inject i JOIN i.injectorContract c"
          + " WHERE c.compositeId.id = ic.compositeId.id"
          + " AND c.compositeId.tenantId = ic.compositeId.tenantId"
          + " AND i.exercise.id = :exerciseId)")
  List<ContractContent> findContractContentsByExerciseId(
      @Param("exerciseId") @NotNull String exerciseId);

  Optional<Inject> findByIdAndExerciseId(@NotNull String id, @NotNull String exerciseId);

  boolean existsByIdAndExerciseId(@NotNull String id, @NotNull String exerciseId);

  // -- SCENARIO --

  Optional<Inject> findByIdAndScenarioId(@NotNull String id, @NotNull String scenarioId);

  boolean existsByIdAndScenarioId(@NotNull String id, @NotNull String scenarioId);

  Set<Inject> findByScenarioId(@NotNull String scenarioId);

  /** The scenario counterpart of {@link #findContractRefsByExerciseId(String)}. */
  @Query(
      "SELECT i.id AS id, i.content AS content, ic.compositeId.id AS contractId"
          + " FROM Inject i"
          + " LEFT JOIN i.injectorContract ic WHERE i.scenario.id = :scenarioId")
  List<InjectContractRef> findContractRefsByScenarioId(
      @Param("scenarioId") @NotNull String scenarioId);

  /** The scenario counterpart of {@link #findContractContentsByExerciseId(String)}. */
  @Query(
      "SELECT ic.compositeId.id AS id, ic.content AS content FROM InjectorContract ic"
          + " WHERE EXISTS (SELECT 1 FROM Inject i JOIN i.injectorContract c"
          + " WHERE c.compositeId.id = ic.compositeId.id"
          + " AND c.compositeId.tenantId = ic.compositeId.tenantId"
          + " AND i.scenario.id = :scenarioId)")
  List<ContractContent> findContractContentsByScenarioId(
      @Param("scenarioId") @NotNull String scenarioId);

  // -- INDEXING --

  @Query(
      value =
          """
    WITH changed_injects AS (
        SELECT i2.inject_id FROM injects i2 WHERE i2.inject_updated_at > :from
        UNION
        SELECT i2.inject_id FROM injects i2
          JOIN injectors_contracts c2 ON c2.injector_contract_id = i2.inject_injector_contract
                                     AND c2.tenant_id = i2.tenant_id
          WHERE c2.injector_contract_updated_at > :from
        UNION
        SELECT d2.inject_parent_id FROM injects_dependencies d2
          WHERE d2.dependency_updated_at > :from
        UNION
        SELECT d2.inject_parent_id FROM injects_dependencies d2
          JOIN injects child2 ON child2.inject_id = d2.inject_children_id
          JOIN injectors_contracts c2 ON c2.injector_contract_id = child2.inject_injector_contract
                                     AND c2.tenant_id = child2.tenant_id
          WHERE c2.injector_contract_updated_at > :from
    ),
    ranked_injects AS (
        -- sort_ts is the indexing sort key AND the cursor value (InjectHandler copies it to
        -- EsInject.base_updated_at, which EsIndexingUtils.computeNewCursor advances on). It must
        -- therefore cover EVERY trigger of changed_injects: the inject itself, its contract, and
        -- its dependency rows / child contracts. A trigger missing from the key would give the row
        -- a sort_ts <= :from: the batch order could put stale keys last, letting the cursor stall
        -- or regress and freeze inject indexing (0 injects after the full-reindex migration).
        -- Filtering on sort_ts > :from then guarantees strict cursor progress (mirrors
        -- InjectExpectationRepository.ranked_expectations).
        SELECT r.inject_id, r.sort_ts
        FROM (
            SELECT ci.inject_id,
                   GREATEST(
                     f.inject_updated_at,
                     COALESCE(ic.injector_contract_updated_at, f.inject_updated_at),
                     COALESCE(dep.dependency_ts, f.inject_updated_at)
                   ) AS sort_ts
            FROM changed_injects ci
            JOIN injects f ON f.inject_id = ci.inject_id
            LEFT JOIN injectors_contracts ic ON ic.injector_contract_id = f.inject_injector_contract
                                            AND ic.tenant_id = f.tenant_id
            LEFT JOIN LATERAL (
                SELECT MAX(GREATEST(d.dependency_updated_at,
                                    COALESCE(cc.injector_contract_updated_at, d.dependency_updated_at))) AS dependency_ts
                FROM injects_dependencies d
                JOIN injects child ON child.inject_id = d.inject_children_id
                LEFT JOIN injectors_contracts cc ON cc.injector_contract_id = child.inject_injector_contract
                                                AND cc.tenant_id = child.tenant_id
                WHERE d.inject_parent_id = f.inject_id
            ) dep ON TRUE
        ) r
        WHERE r.sort_ts > :from
        ORDER BY r.sort_ts ASC
        LIMIT :limit
    )
    SELECT f.inject_id, f.inject_title, f.inject_scenario, f.inject_exercise,
      f.inject_created_at, f.inject_updated_at, f.tenant_id, f.inject_injector_contract,
      ri.sort_ts AS inject_sort_ts,
      ic.injector_contract_updated_at, ins.tracking_sent_date,
      ic.injector_contract_platforms as inject_platforms,
      (SELECT array_agg(icap.attack_pattern_id)
       FROM injectors_contracts_attack_patterns icap
       WHERE icap.injector_contract_id = ic.injector_contract_id
         AND icap.tenant_id = ic.tenant_id) as inject_attack_patterns,
      (SELECT array_agg(ap.phase_id)
       FROM injectors_contracts_attack_patterns icap
       JOIN attack_patterns_kill_chain_phases ap ON ap.attack_pattern_id = icap.attack_pattern_id
       WHERE icap.injector_contract_id = ic.injector_contract_id
         AND icap.tenant_id = ic.tenant_id) as inject_kill_chain_phases,
      (SELECT array_agg(idp.inject_children_id)
       FROM injects_dependencies idp
       WHERE idp.inject_parent_id = f.inject_id) as inject_children,
      (SELECT array_agg(idp.inject_children_id)
       FROM injects_dependencies idp
       WHERE idp.inject_parent_id = f.inject_id) as attack_pattern_children,
      (SELECT array_agg(icap_c.attack_pattern_id)
       FROM injects_dependencies idp
       JOIN injects child ON child.inject_id = idp.inject_children_id
       JOIN injectors_contracts ic_c ON ic_c.injector_contract_id = child.inject_injector_contract
                                    AND ic_c.tenant_id = child.tenant_id
       JOIN injectors_contracts_attack_patterns icap_c ON icap_c.injector_contract_id = ic_c.injector_contract_id
                                                      AND icap_c.tenant_id = ic_c.tenant_id
       WHERE idp.inject_parent_id = f.inject_id) as attack_patterns_children,
      ins.status_name as inject_status_name,
      (SELECT array_agg(it.tag_id)
       FROM injects_tags it WHERE it.inject_id = f.inject_id) as inject_tags,
      (SELECT array_agg(ia.asset_id)
       FROM injects_assets ia WHERE ia.inject_id = f.inject_id) as inject_assets,
      (SELECT array_agg(iag.asset_group_id)
       FROM injects_asset_groups iag WHERE iag.inject_id = f.inject_id) as inject_asset_groups,
      (SELECT array_agg(x.team_id) FROM (
        SELECT ite.team_id FROM injects_teams ite WHERE ite.inject_id = f.inject_id
        UNION ALL
        SELECT et.team_id FROM exercises_teams et WHERE et.exercise_id = f.inject_exercise AND f.inject_all_teams
        UNION ALL
        SELECT st.team_id FROM scenarios_teams st WHERE st.scenario_id = f.inject_scenario AND f.inject_all_teams
      ) x) as inject_teams
    FROM injects f
    JOIN ranked_injects ri ON ri.inject_id = f.inject_id
    LEFT JOIN injects_statuses ins ON ins.status_inject = f.inject_id
    LEFT JOIN injectors_contracts ic ON ic.injector_contract_id = f.inject_injector_contract
                                    AND ic.tenant_id = f.tenant_id
    ORDER BY ri.sort_ts ASC
    """,
      nativeQuery = true)
  List<RawInjectIndexing> findForIndexing(@Param("from") Instant from, @Param("limit") int limit);

  /**
   * Contract id of the challenge publication inject (ChallengeContract.CHALLENGE_PUBLISH in
   * openaev-api). inject_injector_contract holds a contract id, never an injector id: filtering on
   * the challenge injector id matched no inject at all (#8060).
   */
  String CHALLENGE_PUBLISH_CONTRACT_ID = "f8e70b27-a69c-4b9f-a2df-e217c36b3981";

  // Ids only: Hibernate 7 cannot map Inject from a native result set, its tenant-scoped
  // @JoinFormula associations need generated column aliases a plain select i.* does not carry.
  @Query(
      value =
          "select i.inject_id from injects i where i.inject_injector_contract = '"
              + CHALLENGE_PUBLISH_CONTRACT_ID
              + "'"
              + " and i.inject_content like :challengeId",
      nativeQuery = true)
  List<String> findAllIdsForChallengeId(@Param("challengeId") String challengeId);

  @Query(
      value =
          "select i from Inject i "
              + "join i.documents as doc_rel "
              + "join doc_rel.document as doc "
              + "where doc.id = :documentId and i.exercise.id = :exerciseId")
  List<Inject> findAllForExerciseAndDoc(
      @Param("exerciseId") String exerciseId, @Param("documentId") String documentId);

  @Query(
      value =
          "select i from Inject i "
              + "join i.documents as doc_rel "
              + "join doc_rel.document as doc "
              + "where doc.id = :documentId and i.scenario.id = :scenarioId")
  List<Inject> findAllForScenarioAndDoc(
      @Param("scenarioId") String scenarioId, @Param("documentId") String documentId);

  @Modifying
  @Query(
      value =
          "insert into injects (inject_id, inject_title, inject_description, inject_country, inject_city,"
              + "inject_injector_contract, inject_all_teams, inject_enabled, inject_exercise, "
              + "inject_depends_duration, inject_content, tenant_id) "
              + "values (:id, :title, :description, :country, :city, :contract, :allTeams, :enabled, :exercise, :dependsDuration, :content, :tenantId)",
      nativeQuery = true)
  void importSaveForExercise(
      @Param("id") String id,
      @Param("title") String title,
      @Param("description") String description,
      @Param("country") String country,
      @Param("city") String city,
      @Param("contract") String contract,
      @Param("allTeams") boolean allTeams,
      @Param("enabled") boolean enabled,
      @Param("exercise") String exerciseId,
      @Param("dependsDuration") Long dependsDuration,
      @Param("content") String content,
      @Param("tenantId") String tenantId);

  @Modifying
  @Query(
      value =
          "insert into injects (inject_id, inject_title, inject_description, inject_country, inject_city,"
              + "inject_injector_contract, inject_all_teams, inject_enabled, inject_scenario, "
              + "inject_depends_duration, inject_content, tenant_id) "
              + "values (:id, :title, :description, :country, :city, :contract, :allTeams, :enabled, :scenario, :dependsDuration, :content, :tenantId)",
      nativeQuery = true)
  void importSaveForScenario(
      @Param("id") String id,
      @Param("title") String title,
      @Param("description") String description,
      @Param("country") String country,
      @Param("city") String city,
      @Param("contract") String contract,
      @Param("allTeams") boolean allTeams,
      @Param("enabled") boolean enabled,
      @Param("scenario") String scenarioId,
      @Param("dependsDuration") Long dependsDuration,
      @Param("content") String content,
      @Param("tenantId") String tenantId);

  @Modifying
  @Query(
      value =
          "insert into injects (inject_id, inject_title, inject_description, inject_country, inject_city,"
              + "inject_injector_contract, inject_all_teams, inject_enabled, "
              + "inject_depends_duration, inject_content, tenant_id) "
              + "values (:id, :title, :description, :country, :city, :contract, :allTeams, :enabled, :dependsDuration, :content, :tenantId)",
      nativeQuery = true)
  void importSaveStandAlone(
      @Param("id") String id,
      @Param("title") String title,
      @Param("description") String description,
      @Param("country") String country,
      @Param("city") String city,
      @Param("contract") String contract,
      @Param("allTeams") boolean allTeams,
      @Param("enabled") boolean enabled,
      @Param("dependsDuration") Long dependsDuration,
      @Param("content") String content,
      @Param("tenantId") String tenantId);

  @Modifying
  @Query(
      value = "insert into injects_tags (inject_id, tag_id) values (:injectId, :tagId)",
      nativeQuery = true)
  void addTag(@Param("injectId") String injectId, @Param("tagId") String tagId);

  @Modifying
  @Query(
      value = "insert into injects_teams (inject_id, team_id) values (:injectId, :teamId)",
      nativeQuery = true)
  void addTeam(@Param("injectId") String injectId, @Param("teamId") String teamId);

  @Override
  @Query(
      "select count(distinct i) from Inject i "
          + "join i.exercise as e "
          + "join e.grants as grant "
          + "join grant.group.users as user "
          + "where user.id = :userId and i.createdAt > :creationDate")
  long userCount(@Param("userId") String userId, @Param("creationDate") Instant creationDate);

  @Override
  @Query("select count(distinct i) from Inject i where i.createdAt > :creationDate")
  long globalCount(@Param("creationDate") Instant creationDate);

  @Query(
      value =
          " SELECT injects.inject_id, "
              + "coalesce(array_agg(it.team_id) FILTER ( WHERE it.team_id IS NOT NULL ), '{}') as inject_teams "
              + "FROM injects "
              + "LEFT JOIN injects_teams it ON injects.inject_id = it.inject_id "
              + "WHERE injects.inject_id IN :ids AND it.team_id = :teamId "
              + "GROUP BY injects.inject_id",
      nativeQuery = true)
  Set<RawInject> findRawInjectTeams(
      @Param("ids") Collection<String> ids, @Param("teamId") String teamId);

  // -- TEAM --

  /**
   * Bumps all injects of an exercise so the incremental search-engine indexer refreshes their
   * denormalized team linkage (inject_teams, all-teams derivation, expectation team sides).
   */
  @Modifying
  @Query(
      value = "UPDATE injects SET inject_updated_at = now() WHERE inject_exercise = :exerciseId",
      nativeQuery = true)
  @Transactional
  void touchUpdatedAtByExerciseId(@Param("exerciseId") String exerciseId);

  /** Same as {@link #touchUpdatedAtByExerciseId(String)} for scenario injects. */
  @Modifying
  @Query(
      value = "UPDATE injects SET inject_updated_at = now() WHERE inject_scenario = :scenarioId",
      nativeQuery = true)
  @Transactional
  void touchUpdatedAtByScenarioId(@Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects_teams it "
              + "WHERE it.team_id IN :teamIds "
              + "AND EXISTS (SELECT 1 FROM injects i WHERE it.inject_id = i.inject_id AND i.inject_exercise = :exerciseId)",
      nativeQuery = true)
  @Transactional
  void removeTeamsForExercise(
      @Param("exerciseId") final String exerciseId, @Param("teamIds") final List<String> teamIds);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects_teams it "
              + "WHERE it.team_id IN :teamIds "
              + "AND EXISTS (SELECT 1 FROM injects i WHERE it.inject_id = i.inject_id AND i.inject_scenario = :scenarioId)",
      nativeQuery = true)
  @Transactional
  void removeTeamsForScenario(
      @Param("scenarioId") final String scenarioId, @Param("teamIds") final List<String> teamIds);

  @Query(
      value =
          """
    SELECT DISTINCT i.inject_id AS id, i.inject_title AS label, i.inject_created_at
    FROM injects i
    INNER JOIN finding_occurrences fo ON fo.finding_occurrence_inject_id = i.inject_id
    INNER JOIN findings f ON f.finding_id = fo.finding_occurrence_finding_id
    WHERE (:title IS NULL OR LOWER(i.inject_title) LIKE LOWER(CONCAT('%', COALESCE(:title, ''), '%')))
      ORDER BY i.inject_created_at DESC;
    """,
      nativeQuery = true)
  List<Object[]> findAllByTitleLinkedToFindings(@Param("title") String title, Pageable pageable);

  @Query(
      value =
          """
    SELECT DISTINCT i.inject_id AS id, i.inject_title AS label, i.inject_created_at
    FROM injects i
    INNER JOIN finding_occurrences fo ON fo.finding_occurrence_inject_id = i.inject_id
    INNER JOIN findings f ON f.finding_id = fo.finding_occurrence_finding_id
    LEFT JOIN finding_locations fl ON fl.finding_location_id = f.finding_location_id
    LEFT JOIN scenarios_exercises se ON se.exercise_id = i.inject_exercise
    WHERE (i.inject_exercise = :sourceId OR se.scenario_id = :sourceId OR fl.finding_location_asset_id = :sourceId)
      AND (:title IS NULL OR LOWER(i.inject_title) LIKE LOWER(CONCAT('%', COALESCE(:title, ''), '%')))
      ORDER BY i.inject_created_at DESC;
    """,
      nativeQuery = true)
  List<Object[]> findAllByTitleLinkedToFindingsWithContext(
      @Param("sourceId") String sourceId, @Param("title") String title, Pageable pageable);

  @Query(
      value = "SELECT i.inject_content FROM injects i WHERE i.inject_id IN :injectIds",
      nativeQuery = true)
  List<String> findContentsByInjectIds(@NotBlank Set<String> injectIds);

  /**
   * Exercise id + raw inject content for every exercise inject whose content references a
   * content-based target: an AI target ({@code "ai_target"} key) or a raw manual target ({@code
   * "target_selector" = "manual"}). Feeds the simulation list "Target" column: these targets are
   * content references (not JPA relations like injects_assets), so the plain asset join never
   * surfaces them. The LIKE guards keep the scan to relevant rows; the keys are parsed Java-side
   * (via InjectContentUtils) to stay in lockstep with the execution path.
   */
  @Query(
      value =
          "SELECT i.inject_exercise, i.inject_content FROM injects i "
              + "WHERE i.inject_exercise IN :exerciseIds "
              + "AND (i.inject_content LIKE '%\"ai_target\"%' "
              + "OR i.inject_content LIKE '%\"target_selector\"%')",
      nativeQuery = true)
  List<Object[]> findContentTargetContentsByExerciseIds(Set<String> exerciseIds);

  /**
   * Check if an Inject exists by its ID without loading the entity. This is useful for because of
   * the cascade configuration
   *
   * @param id the ID of the Inject to check
   * @return true if the Inject exists, false otherwise
   */
  @Query("SELECT CASE WHEN COUNT(i) > 0 THEN true ELSE false END FROM Inject i WHERE i.id = :id")
  boolean existsByIdWithoutLoading(@Param("id") String id);

  /**
   * Check if an Inject exists by its ID, where the Inject is an atomic testing.
   *
   * @param id ID of the inject to check
   * @return true if the Inject exists and is an atomic testing, false otherwise
   */
  boolean existsByIdAndScenarioIsNullAndExerciseIsNull(String id);

  @Query(
      value =
          "SELECT i.inject_id FROM injects i "
              + "JOIN injectors_contracts ic ON i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "JOIN payloads p ON ic.injector_contract_payload = p.payload_id "
              + "WHERE p.payload_type = '"
              + DNS_RESOLUTION_TYPE
              + "' "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  List<String> findInjectIdsWithDnsResolutionContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects i "
              + "USING injectors_contracts ic, payloads p "
              + "WHERE i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "AND ic.injector_contract_payload = p.payload_id "
              + "AND p.payload_type = '"
              + DNS_RESOLUTION_TYPE
              + "' "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  void deleteAllInjectsWithDnsResolutionContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Query(
      value =
          "SELECT i.inject_id FROM injects i "
              + "JOIN injectors_contracts ic ON i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "JOIN payloads p ON ic.injector_contract_payload = p.payload_id "
              + "WHERE p.payload_type = '"
              + FILE_DROP_TYPE
              + "' "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  List<String> findInjectIdsWithFileDropContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects i "
              + "USING injectors_contracts ic, payloads p "
              + "WHERE i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "AND ic.injector_contract_payload = p.payload_id "
              + "AND p.payload_type = '"
              + FILE_DROP_TYPE
              + "' "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  void deleteAllInjectsWithFileDropContractsByScenarioId(@Param("scenarioId") String scenarioId);

  @Query(
      value =
          "SELECT DISTINCT i.inject_id FROM injects i "
              + "JOIN injectors_contracts ic ON i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "JOIN injectors_contracts_vulnerabilities icv ON ic.injector_contract_id = icv.injector_contract_id "
              + "AND icv.tenant_id = ic.tenant_id "
              + "WHERE i.inject_scenario = :scenarioId",
      nativeQuery = true)
  List<String> findInjectIdsWithVulnerableContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects i "
              + "USING injectors_contracts ic, injectors_contracts_vulnerabilities icv "
              + "WHERE i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "AND ic.injector_contract_id = icv.injector_contract_id "
              + "AND icv.tenant_id = ic.tenant_id "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  void deleteAllInjectsWithVulnerableContractsByScenarioId(@Param("scenarioId") String scenarioId);

  @Query(
      value =
          "SELECT DISTINCT i.inject_id FROM injects i "
              + "JOIN injectors_contracts ic ON i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "JOIN injectors_contracts_attack_patterns icap ON ic.injector_contract_id = icap.injector_contract_id "
              + "AND icap.tenant_id = ic.tenant_id "
              + "WHERE i.inject_scenario = :scenarioId",
      nativeQuery = true)
  List<String> findInjectIdsWithAttackPatternContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects i "
              + "USING injectors_contracts ic, injectors_contracts_attack_patterns icap "
              + "WHERE i.inject_injector_contract = ic.injector_contract_id "
              + "AND ic.tenant_id = i.tenant_id "
              + "AND ic.injector_contract_id = icap.injector_contract_id "
              + "AND icap.tenant_id = ic.tenant_id "
              + "AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  void deleteAllInjectsWithAttackPatternContractsByScenarioId(
      @Param("scenarioId") String scenarioId);

  @Query(
      value =
          "SELECT i.inject_id FROM injects i WHERE i.inject_injector_contract = :injectorContract AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  List<String> findInjectIdsByScenarioIdAndInjectorContract(
      @Param("injectorContract") String injectorContract, @Param("scenarioId") String scenarioId);

  @Modifying
  @Query(
      value =
          "DELETE FROM injects i WHERE i.inject_injector_contract = :injectorContract AND i.inject_scenario = :scenarioId",
      nativeQuery = true)
  void deleteAllByScenarioIdAndInjectorContract(String injectorContract, String scenarioId);

  // Injects that would be cascade-deleted at the DATABASE level (injects.inject_injector_contract
  // references injectors_contracts ON DELETE CASCADE) when the given contracts are deleted. Used
  // to notify the search engine of the doomed inject documents BEFORE the delete, since no JPA
  // lifecycle event fires for DB-level cascades.
  // Tenant-scoped: contract ids are shared across tenants (built-in contracts are seeded with the
  // same UUIDs in every tenant), so without the tenant predicate this would return other tenants'
  // inject ids and de-index their documents.
  @Query(
      value =
          "SELECT i.inject_id FROM injects i "
              + "WHERE i.inject_injector_contract IN (:contractIds) AND i.tenant_id = :tenantId",
      nativeQuery = true)
  List<String> findInjectIdsByInjectorContractIds(
      @Param("contractIds") Collection<String> contractIds, @Param("tenantId") String tenantId);

  // Same purpose for payload deletion: payloads cascade to injectors_contracts, which cascade to
  // injects — two DB-level hops with zero JPA lifecycle events. Tenant-scoped like above (the
  // contract join must also match on tenant_id since injectors_contracts has a composite key).
  @Query(
      value =
          "SELECT i.inject_id FROM injects i "
              + "JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract "
              + "AND ic.tenant_id = i.tenant_id "
              + "WHERE ic.injector_contract_payload = :payloadId AND i.tenant_id = :tenantId",
      nativeQuery = true)
  List<String> findInjectIdsByPayloadId(
      @Param("payloadId") String payloadId, @Param("tenantId") String tenantId);

  @EntityGraph(attributePaths = {"expectations", "injectorContract"})
  @Query("SELECT i FROM Inject i WHERE i.id IN :ids")
  List<Inject> findAllByIdWithExpectations(@Param("ids") List<String> ids);

  @Modifying
  @Query(value = "DELETE FROM injects WHERE inject_id = :id", nativeQuery = true)
  void deleteByIdNative(@Param("id") String id);

  @Modifying
  @Query(value = "DELETE FROM injects WHERE inject_id IN :ids", nativeQuery = true)
  void deleteByAllIdsNative(@Param("ids") List<String> ids);

  @Query("SELECT i FROM Inject i WHERE i.exercise.id = :simulationId")
  List<Inject> findAllInjectBySimulationId(@Param("simulationId") String simulationId);

  // -- PAYLOAD --

  /** Scenario injects and atomic testings: a simulation keeps the version it ran. */
  String OUTSIDE_SIMULATIONS = "i.inject_exercise IS NULL";

  @Query(
      "SELECT i FROM Inject i WHERE i.tenant.id = :tenantId"
          + " AND i.injectorContract.compositeId.id = :injectorContractId AND i.exercise IS NULL")
  List<Inject> findAllOutsideSimulationsByTenantIdAndInjectorContractId(
      @Param("tenantId") String tenantId, @Param("injectorContractId") String injectorContractId);

  /** Ids of the injects of these contracts, except those of finished or canceled simulations. */
  @Query(
      "SELECT i.id FROM Inject i LEFT JOIN i.exercise e WHERE i.tenant.id = :tenantId"
          + " AND i.injectorContract.compositeId.id IN :contractIds"
          + " AND (e IS NULL OR e.status NOT IN ("
          + "io.openaev.database.model.ExerciseStatus.FINISHED,"
          + " io.openaev.database.model.ExerciseStatus.CANCELED))")
  List<String> findInjectIdsByTenantIdAndInjectorContractIdsOutsideEndedSimulations(
      @Param("tenantId") String tenantId, @Param("contractIds") Collection<String> contractIds);

  /** The scenario injects, atomic testings and chained scenario steps running these actions. */
  String USAGES_OF_ACTIONS =
      "(SELECT i.inject_injector_contract AS action_id, i.inject_scenario AS scenario_id"
          + " FROM injects i WHERE i.tenant_id = :tenantId"
          + " AND i.inject_injector_contract IN (:actionIds) AND "
          + OUTSIDE_SIMULATIONS
          + " UNION ALL SELECT "
          + StepRepository.STEP_CONTRACT_ID
          + ", sc.scenario_id "
          + StepRepository.SCENARIO_STEP_TEMPLATES
          + " AND "
          + StepRepository.STEP_CONTRACT_ID
          + " IN (:actionIds)) u";

  // Native: steps hold their action in their JSON data; a read.
  @Query(
      value =
          "SELECT u.action_id AS actionId, COUNT(*) AS usageCount FROM "
              + USAGES_OF_ACTIONS
              + " GROUP BY u.action_id",
      nativeQuery = true)
  List<RawActionUsageCount> countUsagesByTenantIdAndActionIds(
      @Param("tenantId") String tenantId, @Param("actionIds") Collection<String> actionIds);

  // Native: steps hold their action in their JSON data; a read.
  @Query(
      value =
          "SELECT us.scenario_id AS scenarioId, us.scenario_name AS scenarioName,"
              + " COUNT(*) AS usageCount FROM "
              + USAGES_OF_ACTIONS
              + " JOIN scenarios us ON us.scenario_id = u.scenario_id AND us.tenant_id = :tenantId"
              + " GROUP BY us.scenario_id, us.scenario_name",
      nativeQuery = true)
  List<RawScenarioUsageCount> countScenarioUsagesByTenantIdAndActionIds(
      @Param("tenantId") String tenantId, @Param("actionIds") Collection<String> actionIds);
}

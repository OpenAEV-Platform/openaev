package io.openaev.database.repository;

import io.openaev.database.model.Scenario;
import io.openaev.database.raw.RawCatalogInstalledScenario;
import io.openaev.database.raw.RawExerciseSimple;
import io.openaev.database.raw.RawScenario;
import io.openaev.database.raw.RawScenarioSimpleIndexing;
import io.openaev.database.raw.RawScenarioWorkflowFields;
import jakarta.persistence.LockModeType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;

/**
 * Repository interface for {@link Scenario} entities.
 *
 * <p>This repository provides data access operations for scenarios, which are reusable templates
 * for security exercises. Scenarios define collections of injects, team configurations, and
 * recurrence settings. It supports:
 *
 * <ul>
 *   <li>Standard CRUD operations via {@link JpaRepository}
 *   <li>Dynamic filtering via {@link JpaSpecificationExecutor}
 *   <li>Statistical queries via {@link StatisticRepository}
 *   <li>Access-controlled queries respecting user grants
 *   <li>Search engine indexing support
 *   <li>Category management and search
 *   <li>Team assignment operations
 * </ul>
 *
 * @see Scenario
 * @see io.openaev.database.model.Exercise
 * @see io.openaev.database.model.Inject
 */
@Repository
public interface ScenarioRepository
    extends JpaRepository<Scenario, String>,
        StatisticRepository,
        JpaSpecificationExecutor<Scenario> {

  // -- ONE SCENARIO --

  /** Whether the user is in a team of the scenario, as {@code Scenario#getUsers()} derives it. */
  @Query(
      "SELECT COUNT(stu) > 0 FROM ScenarioTeamUser stu"
          + " WHERE stu.scenario.id = :scenarioId AND stu.user.id = :userId")
  boolean isPlayerOfScenario(
      @Param("scenarioId") String scenarioId, @Param("userId") String userId);

  @Query("SELECT s.name FROM Scenario s WHERE s.id = :scenarioId")
  Optional<String> findNameById(@Param("scenarioId") String scenarioId);

  // -- INDEXING --

  @Query(
      value =
          """
    WITH changed_scenarios AS (
        SELECT s.scenario_id FROM scenarios s WHERE s.scenario_updated_at > :from
        UNION
        SELECT inj.inject_scenario FROM injects inj
          WHERE inj.inject_updated_at > :from AND inj.inject_scenario IS NOT NULL
        UNION
        SELECT inj.inject_scenario FROM injects inj
          JOIN injectors_contracts ic ON ic.injector_contract_id = inj.inject_injector_contract
                                     AND ic.tenant_id = inj.tenant_id
          WHERE ic.injector_contract_updated_at > :from AND inj.inject_scenario IS NOT NULL
    ),
    scenario_maxes AS (
        -- One row per changed scenario. Driven from the small changed set so the planner
        -- uses idx_injects_scenario instead of a full Seq Scan of the injects table.
        SELECT inj.inject_scenario AS scenario_id,
               max(inj.inject_updated_at)           AS max_inj,
               max(ic.injector_contract_updated_at) AS max_ic
        FROM changed_scenarios cs
          JOIN injects inj ON inj.inject_scenario = cs.scenario_id
          LEFT JOIN injectors_contracts ic ON ic.injector_contract_id = inj.inject_injector_contract
                                          AND ic.tenant_id = inj.tenant_id
        GROUP BY inj.inject_scenario
    ),
    ranked_scenarios AS (
        SELECT cs.scenario_id,
               GREATEST(s.scenario_updated_at, sm.max_inj, sm.max_ic) AS scenario_injects_updated_at
        FROM changed_scenarios cs
          JOIN scenarios s ON s.scenario_id = cs.scenario_id
          LEFT JOIN scenario_maxes sm ON sm.scenario_id = cs.scenario_id
        ORDER BY scenario_injects_updated_at ASC
        LIMIT :limit
    ),
    -- Pre-aggregate each child collection to one row per scenario BEFORE joining, so the
    -- final assembly never fans out (tags x teams x injects x assets x asset_groups).
    tags_agg AS (
        SELECT st.scenario_id, array_agg(DISTINCT st.tag_id) AS scenario_tags
        FROM scenarios_tags st JOIN ranked_scenarios rs ON rs.scenario_id = st.scenario_id
        GROUP BY st.scenario_id
    ),
    teams_agg AS (
        SELECT ste.scenario_id, array_agg(DISTINCT ste.team_id) AS scenario_teams
        FROM scenarios_teams ste JOIN ranked_scenarios rs ON rs.scenario_id = ste.scenario_id
        GROUP BY ste.scenario_id
    ),
    assets_agg AS (
        SELECT inj.inject_scenario AS scenario_id, array_agg(DISTINCT ia.asset_id) AS scenario_assets
        FROM ranked_scenarios rs
          JOIN injects inj ON inj.inject_scenario = rs.scenario_id
          JOIN injects_assets ia ON ia.inject_id = inj.inject_id
        GROUP BY inj.inject_scenario
    ),
    asset_groups_agg AS (
        SELECT inj.inject_scenario AS scenario_id, array_agg(DISTINCT iag.asset_group_id) AS scenario_asset_groups
        FROM ranked_scenarios rs
          JOIN injects inj ON inj.inject_scenario = rs.scenario_id
          JOIN injects_asset_groups iag ON iag.inject_id = inj.inject_id
        GROUP BY inj.inject_scenario
    ),
    platforms_agg AS (
        SELECT inj.inject_scenario AS scenario_id,
               array_union_agg(ic.injector_contract_platforms) FILTER (WHERE ic.injector_contract_platforms IS NOT NULL) AS scenario_platforms
        FROM ranked_scenarios rs
          JOIN injects inj ON inj.inject_scenario = rs.scenario_id
          JOIN injectors_contracts ic ON ic.injector_contract_id = inj.inject_injector_contract
                                     AND ic.tenant_id = inj.tenant_id
        GROUP BY inj.inject_scenario
    )
    SELECT s.scenario_id, s.scenario_name, s.scenario_recurrence, s.scenario_created_at, s.tenant_id,
           rs.scenario_injects_updated_at,
           t.scenario_tags, tm.scenario_teams, a.scenario_assets, ag.scenario_asset_groups, p.scenario_platforms
    FROM scenarios s
      JOIN ranked_scenarios rs ON rs.scenario_id = s.scenario_id
      LEFT JOIN tags_agg         t  ON t.scenario_id  = s.scenario_id
      LEFT JOIN teams_agg        tm ON tm.scenario_id = s.scenario_id
      LEFT JOIN assets_agg       a  ON a.scenario_id  = s.scenario_id
      LEFT JOIN asset_groups_agg ag ON ag.scenario_id = s.scenario_id
      LEFT JOIN platforms_agg    p  ON p.scenario_id  = s.scenario_id
    ORDER BY rs.scenario_injects_updated_at ASC
    """,
      nativeQuery = true)
  List<RawScenarioSimpleIndexing> findForIndexing(
      @Param("from") Instant from, @Param("limit") int limit);

  // -- SIMULATIONS --

  @Query(
      value =
          "SELECT ex.exercise_id, "
              + "ex.exercise_status, "
              + "ex.exercise_start_date, "
              + "ex.exercise_created_at, "
              + "ex.exercise_updated_at, "
              + "ex.exercise_end_date, "
              + "ex.exercise_name, "
              + "ex.exercise_category, "
              + "ex.exercise_subtitle, "
              + " array_agg(distinct ie.inject_id) FILTER ( WHERE ie.inject_id IS NOT NULL ) as inject_ids, "
              + " array_agg(distinct et.tag_id) FILTER ( WHERE et.tag_id IS NOT NULL ) as exercise_tags "
              + "FROM exercises ex "
              + "LEFT JOIN scenarios_exercises se ON se.exercise_id = ex.exercise_id "
              + "LEFT JOIN scenarios s ON se.scenario_id = s.scenario_id "
              + "LEFT JOIN exercises_tags et ON et.exercise_id = ex.exercise_id "
              + "LEFT JOIN injects_expectations ie ON ex.exercise_id = ie.exercise_id "
              + "WHERE s.scenario_external_reference = :externalReference "
              + "GROUP BY ex.exercise_id ;",
      nativeQuery = true)
  List<RawExerciseSimple> rawAllByExternalReference(
      @Param("externalReference") String externalReference);

  // -- STATISTICS --

  @Override
  @Query(
      "select count(distinct u) from User u "
          + "join u.teams as team "
          + "join team.scenarios as s "
          + "join s.grants as grant "
          + "join grant.group.users as user "
          + "where user.id = :userId and u.createdAt > :creationDate")
  long userCount(String userId, Instant creationDate);

  @Override
  @Query("select count(distinct s) from Scenario s where s.createdAt > :creationDate")
  long globalCount(@Param("creationDate") Instant creationDate);

  // -- RAW SCENARIOS --

  @Query(
      value =
          "SELECT sce.scenario_id, sce.scenario_name, sce.scenario_subtitle, array_agg(sct.tag_id) FILTER (WHERE sct.tag_id IS NOT NULL) as scenario_tags "
              + "FROM scenarios sce "
              + "LEFT JOIN scenarios_tags sct ON sct.scenario_id = sce.scenario_id "
              + "INNER JOIN grants ON grants.grant_resource = sce.scenario_id AND grants.grant_resource_type = 'SCENARIO' "
              + "INNER JOIN groups ON grants.grant_group = groups.group_id "
              + "INNER JOIN users_groups ON groups.group_id = users_groups.group_id "
              + "WHERE users_groups.user_id = :userId "
              + "GROUP BY sce.scenario_id",
      nativeQuery = true)
  List<RawScenarioSimpleIndexing> rawAllGranted(@Param("userId") String userId);

  @Query(
      value =
          "SELECT sce.scenario_id, sce.scenario_name, sce.scenario_subtitle, array_agg(sct.tag_id) FILTER (WHERE sct.tag_id IS NOT NULL) as scenario_tags "
              + "FROM scenarios sce "
              + "LEFT JOIN scenarios_tags sct ON sct.scenario_id = sce.scenario_id "
              + "INNER JOIN grants ON grants.grant_resource = sce.scenario_id AND grants.grant_resource_type = 'SCENARIO' "
              + "INNER JOIN groups ON grants.grant_group = groups.group_id "
              + "INNER JOIN users_groups ON groups.group_id = users_groups.group_id "
              + "WHERE users_groups.user_id = :userId "
              + "AND sce.scenario_id IN :scenarioIds "
              + "GROUP BY sce.scenario_id",
      nativeQuery = true)
  List<RawScenarioSimpleIndexing> rawGrantedByScenarioIds(
      @Param("userId") String userId, @Param("scenarioIds") List<String> scenarioIds);

  @Query(
      value =
          "SELECT sce.scenario_id, sce.tenant_id, sce.scenario_name, sce.scenario_subtitle, array_agg(sct.tag_id) FILTER (WHERE sct.tag_id IS NOT NULL) as scenario_tags "
              + "FROM scenarios sce "
              + "LEFT JOIN scenarios_tags sct ON sct.scenario_id = sce.scenario_id "
              + "GROUP BY sce.scenario_id",
      nativeQuery = true)
  List<RawScenarioSimpleIndexing> rawAll();

  @Query(
      value =
          "SELECT sce.scenario_id, sce.tenant_id, sce.scenario_name, sce.scenario_subtitle, array_agg(sct.tag_id) FILTER (WHERE sct.tag_id IS NOT NULL) as scenario_tags "
              + "FROM scenarios sce "
              + "LEFT JOIN scenarios_tags sct ON sct.scenario_id = sce.scenario_id "
              + "WHERE sce.scenario_id IN :scenarioIds "
              + "GROUP BY sce.scenario_id",
      nativeQuery = true)
  List<RawScenarioSimpleIndexing> rawByScenarioIds(@Param("scenarioIds") List<String> scenarioIds);

  // -- DETAIL --

  // Keep every CTE name distinct from a real table name (hence `exercises_agg` and
  // `scenario_tags_agg`): the tenant SQL inspector matches relations by name, so a CTE named
  // after a v2-active table is rewritten as that table and PostgreSQL refuses the statement.
  @Query(
      value =
          "WITH "
              + "all_users AS ( "
              + "  SELECT st.scenario_id, COUNT(DISTINCT ut.user_id) AS scenario_all_users_number "
              + "  FROM scenarios_teams st "
              + "  JOIN users_teams ut ON ut.team_id = st.team_id "
              + "  WHERE st.scenario_id = :scenarioId "
              + "  GROUP BY st.scenario_id "
              + "), "
              + "scenario_users AS ( "
              + "  SELECT scenario_id, "
              + "         COUNT(DISTINCT user_id) AS scenario_users_number, "
              + "         json_agg(DISTINCT stu.*) FILTER (WHERE stu IS NOT NULL) AS scenario_teams_users "
              + "  FROM scenarios_teams_users stu "
              + "  WHERE scenario_id = :scenarioId "
              + "  GROUP BY scenario_id "
              + "), "
              + "exercises_agg AS ( "
              + "  SELECT scenario_id, "
              + "         array_agg(DISTINCT exercise_id) FILTER (WHERE exercise_id IS NOT NULL) AS scenario_exercises "
              + "  FROM scenarios_exercises "
              + "  WHERE scenario_id = :scenarioId "
              + "  GROUP BY scenario_id "
              + "), "
              + "kill_chain AS ( "
              + "  SELECT i.inject_scenario AS scenario_id, "
              + "         json_agg(DISTINCT kcp.*) FILTER (WHERE kcp.phase_id IS NOT NULL) AS scenario_kill_chain_phases "
              + "  FROM injects i "
              + "  JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract "
              + "    AND ic.tenant_id = i.tenant_id "
              + "  JOIN injectors_contracts_attack_patterns icap ON ic.injector_contract_id = icap.injector_contract_id "
              + "    AND icap.tenant_id = ic.tenant_id "
              + "  JOIN attack_patterns_kill_chain_phases apkcp ON icap.attack_pattern_id = apkcp.attack_pattern_id "
              + "  JOIN kill_chain_phases kcp ON kcp.phase_id = apkcp.phase_id "
              + "  WHERE i.inject_scenario = :scenarioId "
              + "  GROUP BY i.inject_scenario "
              + "), "
              + "platforms AS ( "
              + "  SELECT i.inject_scenario AS scenario_id, "
              + "         array_union_agg(ic.injector_contract_platforms) "
              + "           FILTER (WHERE ic.injector_contract_platforms IS NOT NULL) "
              + "         AS scenario_platforms "
              + "  FROM injects i "
              + "  JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract "
              + "    AND ic.tenant_id = i.tenant_id "
              + "  WHERE i.inject_scenario = :scenarioId "
              + "  GROUP BY i.inject_scenario "
              + "), "
              + "scenario_tags_agg AS ( "
              + "  SELECT scenario_id, "
              + "         array_agg(DISTINCT tag_id) FILTER (WHERE tag_id IS NOT NULL) AS scenario_tags "
              + "  FROM scenarios_tags "
              + "  WHERE scenario_id = :scenarioId "
              + "  GROUP BY scenario_id "
              + "), "
              + "reply_to AS ( "
              + "  SELECT scenario_id, "
              + "         array_agg(DISTINCT scenario_reply_to) "
              + "           FILTER (WHERE scenario_reply_to IS NOT NULL) AS scenario_reply_to "
              + "  FROM scenario_mails_reply_to "
              + "  WHERE scenario_id = :scenarioId "
              + "  GROUP BY scenario_id "
              + ") "
              + "SELECT s.*, "
              + "       au.scenario_all_users_number, "
              + "       su.scenario_users_number, "
              + "       ex.scenario_exercises, "
              + "       kc.scenario_kill_chain_phases, "
              + "       pf.scenario_platforms, "
              + "       sta.scenario_tags, "
              + "       rt.scenario_reply_to, "
              + "       su.scenario_teams_users, "
              + "       sb.user_firstname AS scenario_scheduled_by_firstname, "
              + "       sb.user_lastname AS scenario_scheduled_by_lastname, "
              + "       sb.user_email AS scenario_scheduled_by_email "
              + "FROM scenarios s "
              + "LEFT JOIN users sb ON sb.user_id = s.scenario_scheduled_by "
              + "LEFT JOIN all_users au ON au.scenario_id = s.scenario_id "
              + "LEFT JOIN scenario_users su ON su.scenario_id = s.scenario_id "
              + "LEFT JOIN exercises_agg ex ON ex.scenario_id = s.scenario_id "
              + "LEFT JOIN kill_chain kc ON kc.scenario_id = s.scenario_id "
              + "LEFT JOIN platforms pf ON pf.scenario_id = s.scenario_id "
              + "LEFT JOIN scenario_tags_agg sta ON sta.scenario_id = s.scenario_id "
              + "LEFT JOIN reply_to rt ON rt.scenario_id = s.scenario_id "
              + "WHERE s.scenario_id = :scenarioId",
      nativeQuery = true)
  RawScenario getScenarioByIdAndTenantId(@Param("scenarioId") final String scenarioId);

  /**
   * The chained-workflow fields of a scenario: its workflow id and the platforms its template steps
   * target. Read separately from {@link #getScenarioByIdAndTenantId}, because a workflow inherits
   * its owner's tenant and can never move, so these two fields alone must be read in the scenario's
   * own tenant whatever the caller's scope; the rest of the detail stays under the request's scope.
   */
  @Query(
      value =
          "WITH "
              + "workflow_platforms AS ( "
              + "  SELECT w.workflow_scenario_id AS scenario_id, "
              + "         array_agg(DISTINCT platform.scenario_platform) "
              + "           AS scenario_platforms "
              + "  FROM workflows w "
              + "  JOIN steps st ON st.step_workflow_id = w.workflow_id "
              + "  CROSS JOIN LATERAL jsonb_array_elements_text("
              + "    COALESCE("
              + "      st.step_data -> 'inject_injector_contract' -> 'injector_contract_platforms', "
              + "      '[]'::jsonb"
              + "    )"
              + "  ) AS platform(scenario_platform) "
              + "  WHERE w.workflow_scenario_id = :scenarioId "
              + "    AND w.workflow_status = 'TEMPLATE' "
              + "    AND st.step_status = 'TEMPLATE' "
              + "    AND st.step_template_id IS NULL "
              + "  GROUP BY w.workflow_scenario_id "
              + ") "
              + "SELECT w.workflow_id AS workflow_id, "
              + "       wpf.scenario_platforms AS workflow_platforms "
              + "FROM workflows w "
              + "LEFT JOIN workflow_platforms wpf ON wpf.scenario_id = w.workflow_scenario_id "
              + "WHERE w.workflow_scenario_id = :scenarioId",
      nativeQuery = true)
  RawScenarioWorkflowFields getScenarioWorkflowFields(@Param("scenarioId") final String scenarioId);

  // -- CATEGORY --

  @Query(
      "SELECT DISTINCT s.category FROM Scenario s WHERE LOWER(s.category) LIKE LOWER(CONCAT('%', :searchTerm, '%'))")
  List<String> findDistinctCategoriesBySearchTerm(
      @Param("searchTerm") final String searchTerm, Pageable pageable);

  // -- PAGINATION --

  @NotNull
  @EntityGraph(value = "Scenario.tags-injects", type = EntityGraph.EntityGraphType.LOAD)
  Page<Scenario> findAll(@NotNull Specification<Scenario> spec, @NotNull Pageable pageable);

  // -- TEAM --

  @Modifying
  @Query(
      value =
          "DELETE FROM scenarios_teams st WHERE st.scenario_id = :scenarioId AND st.team_id in :teamIds",
      nativeQuery = true)
  @Transactional
  void removeTeams(
      @Param("scenarioId") final String scenarioId, @Param("teamIds") final List<String> teamIds);

  /**
   * Bumps the scenario updated_at so the incremental search-engine indexer picks up denormalized
   * changes (e.g. join-table mutations done via native queries that bypass JPA timestamps).
   */
  @Modifying
  @Query(
      value = "UPDATE scenarios SET scenario_updated_at = now() WHERE scenario_id = :scenarioId",
      nativeQuery = true)
  @Transactional
  void touchUpdatedAt(@Param("scenarioId") final String scenarioId);

  // -- LOOKUPS --

  Optional<Scenario> findByExercises_Id(String exerciseId);

  Optional<Scenario> findByIdAndTenantId(String id, String tenantId);

  /**
   * A scenario that waits for its approval, under a row lock ({@code SELECT ... FOR UPDATE}) held
   * until the caller's transaction ends. The approval happens once: a concurrent Launch waits, then
   * the scenario no longer matches and it gets nothing.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "SELECT s FROM Scenario s WHERE s.tenant.id = :tenantId AND s.id = :id"
          + " AND s.awaitingApproval = true")
  Optional<Scenario> findWaitingForUpdateByTenantIdAndId(
      @Param("tenantId") String tenantId, @Param("id") String id);

  /** The scenarios among the given ids that belong to the given tenant. */
  @NotNull
  List<Scenario> findAllByIdInAndTenantId(
      @NotNull Collection<String> ids, @NotNull String tenantId);

  /**
   * The scenarios among the given ids that belong to the given tenant. Refuses a null id list, as
   * {@code findAllById} does.
   */
  @NotNull
  default List<Scenario> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  boolean existsByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  /** By-id read keyed on a request's resolved tenant scope. */
  Optional<Scenario> findByIdAndTenantIdIn(
      @NotNull String id, @NotNull Collection<String> tenantIds);

  boolean existsByIdAndTenantIdIn(@NotNull String id, @NotNull Collection<String> tenantIds);

  /**
   * Scenarios generated from the given external references (the STIX id of the threat knowledge
   * they came from), most recently updated first, scoped by the transaction alone. Used by the XTM
   * counterpart lookup another product runs on its threat objects.
   */
  List<Scenario> findAllByExternalReferenceInOrderByUpdatedAtDesc(
      @NotNull Collection<String> externalReferences);

  // -- CATALOGUE --

  boolean existsByCatalogIdentityId(String identityId);

  String INSTALLED_FROM_CATALOG =
      "SELECT i.repository AS repository, i.externalId AS externalId,"
          + " s.catalogVersion AS version, s.id AS scenarioId"
          + " FROM Scenario s JOIN s.catalogIdentity i WHERE s.tenant.id = :tenantId";

  @Query(INSTALLED_FROM_CATALOG + " AND i.externalId IN :externalIds")
  List<RawCatalogInstalledScenario> findInstalledFromCatalogByTenantIdAndExternalIdIn(
      @Param("tenantId") String tenantId, @Param("externalIds") Collection<String> externalIds);

  @Query(INSTALLED_FROM_CATALOG + " AND i.repository = :repository")
  List<RawCatalogInstalledScenario> findInstalledFromCatalogByTenantIdAndRepository(
      @Param("tenantId") String tenantId, @Param("repository") String repository);

  @Query(INSTALLED_FROM_CATALOG + " AND s.id IN :scenarioIds")
  List<RawCatalogInstalledScenario> findInstalledFromCatalogByTenantIdAndIdIn(
      @Param("tenantId") String tenantId, @Param("scenarioIds") Collection<String> scenarioIds);
}

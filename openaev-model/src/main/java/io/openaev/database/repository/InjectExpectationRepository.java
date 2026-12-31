package io.openaev.database.repository;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.ChallengeInjectExpectation;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface InjectExpectationRepository
    extends CrudRepository<BaseInjectExpectation, String>,
        JpaSpecificationExecutor<BaseInjectExpectation> {

  // Native queries that return the entity must also return its formula column.
  String SELECT_EXPECTATIONS_E =
      "SELECT e.*, e.inject_expectation_score AS visibleScore FROM injects_expectations e ";

  // JSON predicates over inject_expectation_results: a result "fills" the expectation when its
  // result text is non-empty. Keys are the Java property names serialized by JsonType (camelCase).
  // LATERAL is a noise word for a function-call FROM item in PostgreSQL (same semantics and plan),
  // but it matters for multi-tenancy v2: the fail-closed TenantStatementInspector only accepts
  // table functions carrying the LATERAL prefix (they unnest a column of the current row, never a
  // whole table). Without it, any query embedding these predicates that also touches a
  // tenant-active table (e.g. collectors) is refused with TENANT_FILTERING_REFUSED (#7007).
  String RESULTS_HAS_NO_RESULT_FOR_SOURCE =
      """
      NOT EXISTS (SELECT 1 FROM inject_expectation_results ier
      WHERE ier.inject_expectation_result_result IS NOT NULL
        AND ier.inject_expectation_result_result <> ''
        AND ier.inject_expectation_result_source_id = :sourceId
        AND ier.inject_expectation_result_inject_expectation_id = e.inject_expectation_id)
      """;
  String RESULTS_HAS_NO_RESULT_AT_ALL =
      """
      NOT EXISTS (SELECT 1 FROM inject_expectation_results ier
      WHERE ier.inject_expectation_result_result IS NOT NULL
        AND ier.inject_expectation_result_result <> ''
        AND ier.inject_expectation_result_inject_expectation_id = e.inject_expectation_id)
      """;

  // A pending row of the source: seeded at creation for each collector expected to answer an agent
  // leaf, and filled by the collector's verdict or by the expiration.
  String RESULTS_HAS_PENDING_RESULT_FOR_SOURCE =
      """
      EXISTS (SELECT 1 FROM inject_expectation_results ier
      WHERE (ier.inject_expectation_result_result IS NULL
          OR ier.inject_expectation_result_result = '')
        AND ier.inject_expectation_result_source_id = :sourceId
        AND ier.inject_expectation_result_inject_expectation_id = e.inject_expectation_id)
      """;
  String EXPECTATION_NOT_EXPIRED =
      """
      e.inject_expectation_created_at + (e.inject_expiration_time * interval '1 second') >= now()
      """;

  @NotNull
  Optional<BaseInjectExpectation> findById(@NotNull String id);

  // An expectation has no tenant column: the join on its inject, a gated table, limits the result
  // to the
  // expectations of an inject in the scope of the transaction.
  @Query("SELECT e FROM InjectExpectation e JOIN e.inject i WHERE e.id = :id")
  Optional<BaseInjectExpectation> findByIdOfInjectInScope(@Param("id") String id);

  @Query("SELECT e FROM InjectExpectation e JOIN e.inject i WHERE e.id IN :ids")
  List<BaseInjectExpectation> findAllByIdOfInjectInScope(@Param("ids") Collection<String> ids);

  // The same join, for a check that needs only the ids: the expectation and its collections are
  // not loaded.
  @Query("SELECT e.id FROM InjectExpectation e JOIN e.inject i WHERE e.id = :id")
  Optional<String> findIdOfInjectInScope(@Param("id") String id);

  @Query("SELECT e.id FROM InjectExpectation e JOIN e.inject i WHERE e.id IN :ids")
  Set<String> findIdsOfInjectInScope(@Param("ids") Collection<String> ids);

  // -- COLLECTOR-POLLED "NOT FILLED" QUERIES --
  // These used to load the entire expectation table for a type and filter in Java; the
  // source/result filtering is now pushed into SQL and the result set is bounded.

  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.agent_id IS NOT NULL "
              + "AND "
              + RESULTS_HAS_NO_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findAgentExpectationsNotFilledForSource(
      @Param("tenantId") String tenantId,
      @Param("type") String type,
      @Param("sourceId") String sourceId,
      @Param("limit") int limit);

  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.agent_id IS NOT NULL "
              + "AND "
              + RESULTS_HAS_NO_RESULT_AT_ALL
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findAgentExpectationsNotFilled(
      @Param("tenantId") String tenantId, @Param("type") String type, @Param("limit") int limit);

  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.agent_id IS NOT NULL AND e.asset_id IS NOT NULL "
              + "AND e.inject_expectation_created_at >= :createdAfter "
              + "AND "
              + RESULTS_HAS_NO_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findAgentExpectationsNotFilledForSourceCreatedAfter(
      @Param("tenantId") String tenantId,
      @Param("type") String type,
      @Param("sourceId") String sourceId,
      @Param("createdAfter") Instant createdAfter,
      @Param("limit") int limit);

  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.agent_id IS NOT NULL AND e.asset_id IS NOT NULL "
              + "AND e.inject_expectation_created_at >= :createdAfter "
              + "AND "
              + RESULTS_HAS_NO_RESULT_AT_ALL
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findAgentExpectationsNotFilledCreatedAfter(
      @Param("tenantId") String tenantId,
      @Param("type") String type,
      @Param("createdAfter") Instant createdAfter,
      @Param("limit") int limit);

  // A pending expectation is an expectation without score.
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.inject_expectation_score IS NULL "
              + "AND "
              + RESULTS_HAS_NO_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findExpectationsNotFilledForSource(
      @Param("tenantId") String tenantId,
      @Param("type") String type,
      @Param("sourceId") String sourceId,
      @Param("limit") int limit);

  // Agentless detection/prevention expectations (e.g. AI adversarial injects whose target is an AI
  // model/agent rather than an endpoint with an installed agent). Used by AI defense collectors
  // (LLM firewall / guardrail) which correlate via the per-inject AI request marker.
  // Only LEAF asset expectations are returned (asset_id IS NOT NULL): asset-group parents
  // (asset_id NULL, asset_group_id set) are never fulfilled directly - their score is recomputed by
  // propagation from the asset leaves - and updating them directly would dereference a null asset.
  // Two additional guards keep collectors away from expectations that are not theirs to answer:
  // 1. PARENT asset expectations (same shape: asset set, agent null) whose asset has agent-level
  //    children are excluded - their score is derived from the agents, and a collector answering
  //    the parent directly would clobber that derived verdict (e.g. an LLM firewall stamping
  //    "Not Detected" on an endpoint parent whose EDR agents were already green).
  // 2. When the expectation restricts its expected security platform types, only collectors whose
  //    security platform matches one of those types receive it (empty/null means any platform).
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.agent_id IS NULL "
              + "AND e.asset_id IS NOT NULL "
              + "AND NOT EXISTS (SELECT 1 FROM injects_expectations child "
              + "  WHERE child.inject_id = e.inject_id "
              + "  AND child.asset_id = e.asset_id "
              + "  AND child.inject_expectation_type = e.inject_expectation_type "
              + "  AND child.agent_id IS NOT NULL) "
              + "AND (e.inject_expectation_expected_security_platforms IS NULL "
              + "  OR jsonb_typeof(e.inject_expectation_expected_security_platforms::jsonb) <> 'array' "
              + "  OR jsonb_array_length(e.inject_expectation_expected_security_platforms::jsonb) = 0 "
              + "  OR EXISTS (SELECT 1 FROM collectors c "
              + "    JOIN assets sp ON sp.asset_id = c.collector_security_platform "
              + "    WHERE c.collector_id = :sourceId "
              + "    AND sp.security_platform_type IS NOT NULL "
              + "    AND jsonb_exists(e.inject_expectation_expected_security_platforms::jsonb, sp.security_platform_type))) "
              + "AND "
              + RESULTS_HAS_NO_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findAgentlessExpectationsNotFilledForSource(
      @Param("tenantId") String tenantId,
      @Param("type") String type,
      @Param("sourceId") String sourceId,
      @Param("limit") int limit);

  // Logging agent leaves still awaited from the source. Unlike the Detection feed, the source must
  // hold a pending row: the leaf was seeded for it at creation (it declared LOGGING and matches the
  // expected security platforms), and that row is filled once it answers or the leaf expires.
  // Native: correlated EXISTS and interval arithmetic; read-only, so no session side effect is
  // lost.
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = 'LOGGING' "
              + "AND e.agent_id IS NOT NULL "
              + "AND "
              + EXPECTATION_NOT_EXPIRED
              + "AND "
              + RESULTS_HAS_PENDING_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findLoggingAgentExpectationsPendingForSource(
      @Param("tenantId") String tenantId,
      @Param("sourceId") String sourceId,
      @Param("limit") int limit);

  // Logging agentless leaves not answered by the source. Agentless leaves carry no pending row, so
  // the eligibility is checked here: the source declared LOGGING and matches the expected security
  // platforms, and the leaf has not expired (the expiration answers it under another source).
  // Native: correlated EXISTS, array and jsonb operators, interval arithmetic; read-only, so no
  // session side effect is lost.
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = 'LOGGING' "
              + "AND e.agent_id IS NULL "
              + "AND e.asset_id IS NOT NULL "
              + "AND NOT EXISTS (SELECT 1 FROM injects_expectations child "
              + "  WHERE child.inject_id = e.inject_id "
              + "  AND child.asset_id = e.asset_id "
              + "  AND child.inject_expectation_type = e.inject_expectation_type "
              + "  AND child.agent_id IS NOT NULL) "
              + "AND EXISTS (SELECT 1 FROM collectors c "
              + "  WHERE c.collector_id = :sourceId "
              + "  AND c.tenant_id = :tenantId "
              + "  AND 'LOGGING' = ANY(c.collector_supported_expectation_types)) "
              + "AND (e.inject_expectation_expected_security_platforms IS NULL "
              + "  OR jsonb_typeof(e.inject_expectation_expected_security_platforms::jsonb) <> 'array' "
              + "  OR jsonb_array_length(e.inject_expectation_expected_security_platforms::jsonb) = 0 "
              + "  OR EXISTS (SELECT 1 FROM collectors c "
              + "    JOIN assets sp ON sp.asset_id = c.collector_security_platform "
              + "    WHERE c.collector_id = :sourceId "
              + "    AND sp.security_platform_type IS NOT NULL "
              + "    AND jsonb_exists(e.inject_expectation_expected_security_platforms::jsonb, sp.security_platform_type))) "
              + "AND "
              + EXPECTATION_NOT_EXPIRED
              + "AND "
              + RESULTS_HAS_NO_RESULT_FOR_SOURCE
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findLoggingAgentlessExpectationsNotFilledForSource(
      @Param("tenantId") String tenantId,
      @Param("sourceId") String sourceId,
      @Param("limit") int limit);

  // A pending expectation is an expectation without score (see findExpectationsNotFilledForSource)
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_type = :type "
              + "AND e.inject_expectation_score IS NULL "
              + "AND "
              + RESULTS_HAS_NO_RESULT_AT_ALL
              + "ORDER BY e.inject_expectation_created_at ASC LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findExpectationsNotFilled(
      @Param("tenantId") String tenantId, @Param("type") String type, @Param("limit") int limit);

  /**
   * Finds pending (without score) and expired LEAF expectations for the expiration manager.
   *
   * <p>A parent is never answered directly: it is derived from its children once they expire. It is
   * therefore excluded from the batch, otherwise parents older than their children (a team is saved
   * before its players) would fill the limit run after run and starve the leaves. The leaf rule
   * mirrors the behaviors' {@code getLeaves}, on the target columns only (results may stay empty,
   * e.g. no collector):
   *
   * <ul>
   *   <li>an asset group expectation is always a parent;
   *   <li>an asset expectation is a parent when agent expectations of the same asset exist;
   *   <li>a team expectation is a parent when player expectations of the same team, name and
   *       context (article, challenge) exist.
   * </ul>
   */
  // Native: correlated NOT EXISTS on the same table and interval arithmetic; read-only, so no
  // session side effect is lost.
  @Query(
      value =
          SELECT_EXPECTATIONS_E
              + "JOIN injects i ON i.inject_id = e.inject_id "
              + "WHERE i.tenant_id = :tenantId "
              + "AND e.inject_expectation_score IS NULL "
              + "AND e.inject_expectation_created_at + (e.inject_expiration_time * interval '1 second') < now() "
              // Already closed as untested (BaseInjectExpectation.UNTESTED_RESULT_PREFIX): its null
              // score is an unknown outcome, not a pending one. A later proof re-scores it from
              // the trace-ingestion path (findUntestedLeavesByInjectId)
              + "AND NOT EXISTS (SELECT 1 FROM inject_expectation_results r "
              + "  WHERE r.inject_expectation_result_inject_expectation_id = e.inject_expectation_id "
              + "  AND r.inject_expectation_result_result LIKE 'Untested%') "
              // A vulnerability, detection or prevention expectation never expires while its
              // execution on the target can still end: the inject is in progress and the target has
              // no COMPLETE trace yet (the timeout reaper closes it at the execution timeout)
              + "AND NOT (e.inject_expectation_type IN ('VULNERABILITY', 'DETECTION', 'PREVENTION') "
              + "  AND EXISTS (SELECT 1 FROM injects_statuses s "
              + "    WHERE s.status_inject = e.inject_id "
              + "    AND s.status_name IN ('QUEUING', 'EXECUTING', 'PENDING') "
              + "    AND (e.agent_id IS NULL OR NOT EXISTS (SELECT 1 FROM execution_traces t "
              + "      WHERE t.execution_inject_status_id = s.status_id "
              + "      AND t.tenant_id = :tenantId "
              + "      AND t.execution_agent_id = e.agent_id "
              + "      AND t.execution_action = 'COMPLETE')))) "
              // A payload that started late leaves the security platforms the time to report on it
              + "AND NOT (e.inject_expectation_type IN ('DETECTION', 'PREVENTION') "
              + "  AND EXISTS (SELECT 1 FROM injects_statuses s "
              + "    JOIN execution_traces t ON t.execution_inject_status_id = s.status_id "
              + "    WHERE s.status_inject = e.inject_id "
              + "    AND t.tenant_id = :tenantId "
              + "    AND t.execution_agent_id = e.agent_id "
              + "    AND t.execution_action = 'START' "
              + "    AND t.execution_time + (LEAST("
              + BaseInjectExpectation.COLLECTOR_LATENCY_MARGIN_SECONDS
              + ", e.inject_expiration_time / 2) * interval '1 second') > now())) "
              + "AND NOT (e.asset_group_id IS NOT NULL "
              + "  AND e.asset_id IS NULL AND e.agent_id IS NULL) "
              + "AND NOT (e.asset_id IS NOT NULL AND e.agent_id IS NULL "
              + "  AND EXISTS (SELECT 1 FROM injects_expectations child "
              + "    WHERE child.inject_id = e.inject_id "
              + "    AND child.inject_expectation_type = e.inject_expectation_type "
              + "    AND child.asset_id = e.asset_id "
              + "    AND child.agent_id IS NOT NULL)) "
              + "AND NOT (e.team_id IS NOT NULL AND e.user_id IS NULL "
              + "  AND EXISTS (SELECT 1 FROM injects_expectations child "
              + "    WHERE child.inject_id = e.inject_id "
              + "    AND child.inject_expectation_type = e.inject_expectation_type "
              + "    AND child.team_id = e.team_id "
              + "    AND child.user_id IS NOT NULL "
              + "    AND child.inject_expectation_name "
              + "      IS NOT DISTINCT FROM e.inject_expectation_name "
              + "    AND child.article_id IS NOT DISTINCT FROM e.article_id "
              + "    AND child.challenge_id IS NOT DISTINCT FROM e.challenge_id)) "
              + "ORDER BY e.inject_expectation_created_at ASC "
              + "LIMIT :limit",
      nativeQuery = true)
  List<BaseInjectExpectation> findPendingExpiredLeafExpectations(
      @Param("tenantId") String tenantId, @Param("limit") int limit);

  @Query(value = "select i from InjectExpectation i where i.exercise.id = :exerciseId")
  List<BaseInjectExpectation> findAllForExercise(@Param("exerciseId") String exerciseId);

  /**
   * Count of a simulation's still-open (unscored) expectations. An expectation gets a non-null
   * {@code score} once its verdict lands (a detection/prevention result arrives, a collector or
   * human fills it, or the expiration manager scores it as missed); a NULL score means it is still
   * awaiting that result. Zero means nothing is pending - used by the autonomous idle/stall
   * watchdog to exempt a silent-but-legitimate {@code await_finding} park (e.g. a phishing lure
   * whose inject already EXECUTED but whose click/detection expectation is still open) from being
   * settled as stalled.
   */
  @Query(
      "SELECT COUNT(i) FROM InjectExpectation i WHERE i.exercise.id = :exerciseId "
          + "AND i.score IS NULL "
          // An untested expectation (BaseInjectExpectation.UNTESTED_RESULT_PREFIX) is closed
          + "AND NOT EXISTS (SELECT r FROM InjectExpectationResult r "
          + "  WHERE r.injectExpectation = i AND r.result LIKE 'Untested%')")
  long countOpenByExerciseId(@Param("exerciseId") String exerciseId);

  /**
   * The expectations of an inject closed as untested (no score, an untested result line, see
   * BaseInjectExpectation.UNTESTED_RESULT_PREFIX): the candidates for a re-score when a proof that
   * the test completed (a SUCCESS execution trace) arrives after the expiration.
   */
  @Query(
      "SELECT DISTINCT i FROM InjectExpectation i JOIN i.results r "
          + "WHERE i.inject.id = :injectId AND i.score IS NULL "
          + "AND r.result LIKE 'Untested%'")
  List<BaseInjectExpectation> findUntestedLeavesByInjectId(@Param("injectId") String injectId);

  @Query(value = "select i from InjectExpectation i where i.inject.id = :injectId")
  List<BaseInjectExpectation> findAllByInjectId(@Param("injectId") @NotBlank final String injectId);

  /**
   * Pre-loads agent / asset / assetGroup relations of all {@link TechnicalInjectExpectation}
   * instances for a given inject into the Hibernate session cache via JOIN FETCH. Must be called
   * before {@link #findAllByInjectId(String, String)} so that when the native query returns the
   * same rows, Hibernate serves already-hydrated instances instead of issuing extra lazy-load
   * queries for each relation.
   */
  @Query(
      "SELECT t FROM TechnicalInjectExpectation t "
          + "LEFT JOIN FETCH t.agent "
          + "LEFT JOIN FETCH t.asset "
          + "LEFT JOIN FETCH t.assetGroup "
          + "WHERE t.inject.id = :injectId "
          + "AND t.inject.tenant.id = :tenantId")
  List<BaseInjectExpectation> findTechnicalByInjectIdWithRelations(
      @Param("injectId") @NotBlank String injectId, @Param("tenantId") @NotBlank String tenantId);

  @Query(
      value =
          SELECT_EXPECTATIONS_E + "WHERE e.exercise_id = :exerciseId AND e.inject_id = :injectId",
      nativeQuery = true)
  List<BaseInjectExpectation> findAllForExerciseAndInject(
      @Param("exerciseId") @NotBlank final String exerciseId,
      @Param("injectId") @NotBlank final String injectId);

  // JOIN FETCH i.challenge: challenge is now v2-active, and ChallengeService reads/mutates
  // (setVirtualPublication, getMaxAttempts) the returned challenge in-session. Left as a plain
  // LAZY nav, the setter call would force a second, separate SELECT on challenges outside this
  // query's own tenant-scoped read shape. Fetching it here keeps the challenge scoped by the same
  // statement the inspector already rewrites, instead of an unguarded later proxy initialization.
  @Query(
      value =
          "select i from InjectExpectation i JOIN FETCH i.challenge where i.exercise.id = :exerciseId "
              + "and i.type = 'CHALLENGE' and i.user.id = :userId ")
  List<ChallengeInjectExpectation> findChallengeExpectationsByExerciseAndUser(
      @Param("exerciseId") String exerciseId, @Param("userId") String userId);

  @Query(
      value =
          "select i from InjectExpectation i JOIN FETCH i.challenge where i.user.id = :userId "
              + "and i.exercise.id = :exerciseId and i.challenge.id = :challengeId and i.type = 'CHALLENGE' ")
  List<ChallengeInjectExpectation> findByUserAndExerciseAndChallenge(
      @Param("userId") String userId,
      @Param("exerciseId") String exerciseId,
      @Param("challengeId") String challengeId);

  // -- BY TARGET TYPE

  @Query(
      value =
          "select i from InjectExpectation i "
              + "where i.inject.id = :injectId "
              + "and i.user.id = :playerId "
              + "ORDER BY i.type, i.createdAt")
  List<BaseInjectExpectation> findAllByInjectAndPlayer(
      @Param("injectId") @NotBlank final String injectId,
      @Param("playerId") @NotBlank final String playerId);

  // -- RETRIEVE EXPECTATIONS FOR TEAM AND NOT FOR PLAYERS
  @Query(
      value =
          "select i from InjectExpectation i where i.inject.id = :injectId and i.team.id = :teamId and i.user is null")
  List<BaseInjectExpectation> findAllByInjectAndTeam(
      @Param("injectId") @NotBlank final String injectId,
      @Param("teamId") @NotBlank final String teamId);

  // -- BY AGENT / ASSET / ASSET GROUP TARGET --
  // These queries select from the base InjectExpectation entity: agent/asset
  // targets can carry MANUAL expectations too, so the results MUST be typed as
  // BaseInjectExpectation (typing them TechnicalInjectExpectation makes Spring
  // Data throw a ConversionFailedException as soon as a manual row matches).

  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.agent.id = :agentId "
              + "ORDER BY i.type, i.createdAt")
  List<BaseInjectExpectation> findAllByInjectAndAgent(
      @Param("injectId") @NotBlank String injectId, @Param("agentId") @NotBlank String agentId);

  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.asset.id = :assetId "
              + "AND i.agent IS NULL "
              + "ORDER BY i.type, i.createdAt")
  List<BaseInjectExpectation> findAllByInjectAndAsset(
      @Param("injectId") @NotBlank String injectId, @Param("assetId") @NotBlank String assetId);

  // Agent-level expectation rows of an asset (any technical type). Used to mirror
  // the agents' security-platform results onto the asset target-results view.
  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.asset.id = :assetId "
              + "AND i.agent IS NOT NULL "
              + "ORDER BY i.type, i.createdAt")
  List<BaseInjectExpectation> findAllAgentExpectationsByInjectAndAsset(
      @Param("injectId") @NotBlank String injectId, @Param("assetId") @NotBlank String assetId);

  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.asset.id = :assetId "
              + "AND i.type = :expectationType "
              + "AND i.agent IS NOT NULL "
              + "ORDER BY i.type, i.createdAt")
  List<TechnicalInjectExpectation> findAllWithAgentsByInjectAndAsset(
      @Param("injectId") @NotBlank String injectId,
      @Param("assetId") @NotBlank String assetId,
      @Param("expectationType") @NotBlank BaseInjectExpectation.EXPECTATION_TYPE expectationType);

  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.assetGroup.id = :assetGroupId "
              + "AND i.asset IS NULL "
              + "AND i.agent IS NULL ")
  List<BaseInjectExpectation> findAllByInjectAndAssetGroup(
      @Param("injectId") @NotBlank final String injectId,
      @Param("assetGroupId") @NotBlank final String assetGroupId);

  // Child expectation rows (asset AND agent levels) of an asset group. Used to mirror
  // the children's security-platform results onto the asset-group target-results view.
  @Query(
      value =
          "SELECT i FROM InjectExpectation i "
              + "WHERE i.inject.id = :injectId "
              + "AND i.assetGroup.id = :assetGroupId "
              + "AND (i.asset IS NOT NULL OR i.agent IS NOT NULL) "
              + "ORDER BY i.type, i.createdAt")
  List<BaseInjectExpectation> findAllChildExpectationsByInjectAndAssetGroup(
      @Param("injectId") @NotBlank final String injectId,
      @Param("assetGroupId") @NotBlank final String assetGroupId);

  @Query(
      """
      SELECT i.id AS inject_expectation_id, inj.id AS inject_id, ex.id AS exercise_id,
        t.id AS team_id, ag.id AS agent_id, a.id AS asset_id, g.id AS asset_group_id,
        cast(i.type AS String) AS inject_expectation_type, u.id AS user_id,
        i.visibleScore AS inject_expectation_score,
        i.expectedScore AS inject_expectation_expected_score,
        i.expectationGroup AS inject_expectation_group
      FROM InjectExpectation i JOIN i.inject inj LEFT JOIN i.exercise ex LEFT JOIN i.team t
        LEFT JOIN i.agent ag LEFT JOIN i.asset a LEFT JOIN i.assetGroup g LEFT JOIN i.user u
      WHERE inj.id IN :injectIds
        AND u IS NULL AND ag IS NULL
        AND (a IS NULL OR g IS NULL OR a MEMBER OF inj.assets)
      """)
  // Global score aggregates primary (target-level) expectations only: team rows, asset-group
  // parent rows and directly-targeted asset rows. Player and agent rows are excluded, and so are
  // the per-asset children of a targeted asset group (asset_id and asset_group_id both set,
  // asset not a direct inject target): their verdict is already rolled up into the group parent
  // row according to the configured validation mode (all assets / at least one asset), so
  // counting them again dilutes a failed group into a PARTIAL global score.
  List<RawInjectExpectationIndexing> rawForComputeGlobalByInjectIds(
      @Param("injectIds") Set<String> injectIds);

  @Query(
      value =
          """
    select i from InjectExpectation i
      where i.inject.id in :injectIds
      and i.user IS NULL
      and i.agent IS NULL
      and (i.asset IS NULL OR i.assetGroup IS NULL
          or i.asset member of i.inject.assets)
    """)
  List<BaseInjectExpectation> forComputeGlobalByInjectIds(
      @Param("injectIds") @NotBlank final Set<String> injectIds);

  @Query(
      """
      SELECT i.id AS inject_expectation_id, inj.id AS inject_id, ex.id AS exercise_id,
        t.id AS team_id, ag.id AS agent_id, a.id AS asset_id, g.id AS asset_group_id,
        cast(i.type AS String) AS inject_expectation_type, u.id AS user_id,
        i.visibleScore AS inject_expectation_score,
        i.expectedScore AS inject_expectation_expected_score,
        i.expectationGroup AS inject_expectation_group
      FROM InjectExpectation i JOIN i.inject inj LEFT JOIN i.exercise ex LEFT JOIN i.team t
        LEFT JOIN i.agent ag LEFT JOIN i.asset a LEFT JOIN i.assetGroup g LEFT JOIN i.user u
      WHERE ex.id IN :exerciseIds
        AND u IS NULL AND ag IS NULL
        AND (a IS NULL OR g IS NULL OR a MEMBER OF inj.assets)
      """)
  // Same primary-expectation filtering as rawForComputeGlobalByInjectIds (see comment there).
  List<RawInjectExpectationIndexing> rawForComputeGlobalByExerciseIds(
      @Param("exerciseIds") Set<String> exerciseIds);

  @Query(
      value =
          "select i from InjectExpectation i where i.inject.id in :injectIds"
              + " and i.agent is null and i.user is null"
              + " and (i.asset is null or i.assetGroup is null"
              + "   or i.asset.id in (select a.id from Inject inj join inj.assets a where inj.id = i.inject.id))")
  // Same primary-expectation filtering as rawForComputeGlobalByInjectIds (see comment there).
  List<BaseInjectExpectation> findAllForGlobalScoreByInjects(
      @Param("injectIds") Set<String> injectIds);

  // -- INDEXING --

  @Query(
      value =
          """
    WITH changed_expectations AS (
        -- Per-player rows (user_id NOT NULL) are excluded everywhere: the team-level row already
        -- represents the players (same rule as the global-score queries above), and indexing both
        -- would double-count every manual expectation in dashboard statistics.
        SELECT ie.inject_expectation_id FROM injects_expectations ie
          WHERE ie.agent_id IS NULL AND ie.user_id IS NULL
            AND ie.inject_expectation_updated_at > :from
        UNION
        SELECT ie.inject_expectation_id FROM injects_expectations ie
          JOIN injects i ON i.inject_id = ie.inject_id
          WHERE ie.agent_id IS NULL AND ie.user_id IS NULL AND i.inject_updated_at > :from
        UNION
        SELECT ie.inject_expectation_id FROM injects_expectations ie
          JOIN injects i ON i.inject_id = ie.inject_id
          JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract
                                     AND ic.tenant_id = i.tenant_id
          WHERE ie.agent_id IS NULL AND ie.user_id IS NULL
            AND ic.injector_contract_updated_at > :from
        UNION
        -- Parent (agentless) expectation must be reindexed when one of its agent-level
        -- children changed. EXISTS avoids the parent x child cartesian self-join.
        SELECT parent_ie.inject_expectation_id
          FROM injects_expectations parent_ie
          WHERE parent_ie.agent_id IS NULL AND parent_ie.user_id IS NULL
            AND EXISTS (
              SELECT 1 FROM injects_expectations child_ie
              WHERE child_ie.inject_id = parent_ie.inject_id
                AND child_ie.agent_id IS NOT NULL
                AND child_ie.inject_expectation_updated_at > :from)
        UNION
        -- An asset-group expectation rolls up its asset-level children too (an agentless asset
        -- is its own leaf, see agent_security_platforms below): reindex it when one of them
        -- changed, not only when an agent-level child did.
        SELECT parent_ie.inject_expectation_id
          FROM injects_expectations parent_ie
          WHERE parent_ie.agent_id IS NULL AND parent_ie.user_id IS NULL
            AND parent_ie.asset_id IS NULL AND parent_ie.asset_group_id IS NOT NULL
            AND EXISTS (
              SELECT 1 FROM injects_expectations child_ie
              WHERE child_ie.inject_id = parent_ie.inject_id
                AND child_ie.agent_id IS NULL AND child_ie.user_id IS NULL
                AND child_ie.asset_id IS NOT NULL
                AND child_ie.asset_group_id = parent_ie.asset_group_id
                AND child_ie.inject_expectation_type = parent_ie.inject_expectation_type
                AND child_ie.inject_expectation_updated_at > :from)
    ),
    child_updates AS (
        -- A child can change without rewriting its parent (same score after the rollup), so the
        -- parent is dated by its latest child too.
        SELECT parent_ie.inject_expectation_id,
               MAX(child_ie.inject_expectation_updated_at) AS child_updated_at
        FROM changed_expectations ce
        JOIN injects_expectations parent_ie ON parent_ie.inject_expectation_id = ce.inject_expectation_id
        JOIN injects_expectations child_ie
          ON child_ie.inject_id = parent_ie.inject_id
         AND child_ie.user_id IS NULL
         AND child_ie.inject_expectation_type = parent_ie.inject_expectation_type
         AND (parent_ie.asset_id IS NULL OR child_ie.asset_id = parent_ie.asset_id)
         AND (parent_ie.asset_group_id IS NULL OR child_ie.asset_group_id = parent_ie.asset_group_id)
         AND (
           child_ie.agent_id IS NOT NULL
           OR (parent_ie.asset_id IS NULL AND parent_ie.asset_group_id IS NOT NULL
               AND child_ie.asset_id IS NOT NULL))
        GROUP BY parent_ie.inject_expectation_id
    ),
    ranked_expectations AS (
        SELECT ce.inject_expectation_id,
               GREATEST(ie.inject_expectation_updated_at, i.inject_updated_at, COALESCE(ic.injector_contract_updated_at, ie.inject_expectation_updated_at), cu.child_updated_at) AS sort_ts
        FROM changed_expectations ce
        JOIN injects_expectations ie ON ie.inject_expectation_id = ce.inject_expectation_id
        JOIN injects i ON i.inject_id = ie.inject_id
        LEFT JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract
                                        AND ic.tenant_id = i.tenant_id
        LEFT JOIN child_updates cu ON cu.inject_expectation_id = ie.inject_expectation_id
        WHERE GREATEST(ie.inject_expectation_updated_at, i.inject_updated_at, COALESCE(ic.injector_contract_updated_at, ie.inject_expectation_updated_at), cu.child_updated_at) > :from
        ORDER BY sort_ts ASC
        LIMIT :limit
    ),
    base AS (
        -- One row per ranked expectation (1:1 joins only — no fan-out).
        SELECT ie.inject_expectation_id, ie.inject_expectation_name, ie.inject_expectation_description, ie.inject_expectation_type,
               ie.inject_expectation_score, ie.inject_expectation_expected_score, ie.inject_expiration_time,
               ie.inject_expectation_group, ie.inject_expectation_created_at,
               ie.exercise_id, ie.inject_id, ie.user_id, ie.team_id, ie.agent_id, ie.asset_id, ie.asset_group_id,
               i.tenant_id, i.inject_title, i.inject_injector_contract AS contract_id,
               GREATEST(ie.inject_expectation_updated_at, i.inject_updated_at, COALESCE(ic.injector_contract_updated_at, ie.inject_expectation_updated_at), cu.child_updated_at) AS inject_expectation_updated_at
        FROM injects_expectations ie
        JOIN ranked_expectations re ON ie.inject_expectation_id = re.inject_expectation_id
        LEFT JOIN injects i ON i.inject_id = ie.inject_id
        LEFT JOIN injectors_contracts ic ON ic.injector_contract_id = i.inject_injector_contract
                                        AND ic.tenant_id = i.tenant_id
        LEFT JOIN child_updates cu ON cu.inject_expectation_id = ie.inject_expectation_id
    ),
    ap_agg AS (
        -- Keyed on (contract, tenant), like the link table itself: a contract id is shared across
        -- tenants, so aggregating on the id alone would carry another tenant's mapping into this
        -- tenant's document.
        SELECT ic_ap.injector_contract_id, ic_ap.tenant_id, array_agg(DISTINCT ic_ap.attack_pattern_id) AS attack_pattern_ids
        FROM injectors_contracts_attack_patterns ic_ap
        WHERE (ic_ap.injector_contract_id, ic_ap.tenant_id)
              IN (SELECT contract_id, tenant_id FROM base WHERE contract_id IS NOT NULL)
        GROUP BY ic_ap.injector_contract_id, ic_ap.tenant_id
    ),
    dom_agg AS (
        SELECT ic_d.injector_contract_id, ic_d.tenant_id, array_agg(DISTINCT ic_d.domain_id) AS domain_ids
        FROM injectors_contracts_domains ic_d
        WHERE (ic_d.injector_contract_id, ic_d.tenant_id)
              IN (SELECT contract_id, tenant_id FROM base WHERE contract_id IS NOT NULL)
        GROUP BY ic_d.injector_contract_id, ic_d.tenant_id
    ),
    track_agg AS (
        SELECT ins.status_inject AS inject_id, max(ins.tracking_sent_date) AS tracking_sent_date
        FROM injects_statuses ins
        WHERE ins.status_inject IN (SELECT inject_id FROM base WHERE inject_id IS NOT NULL)
        GROUP BY ins.status_inject
    ),
    scen_agg AS (
        SELECT se.exercise_id, max(se.scenario_id) AS scenario_id
        FROM scenarios_exercises se
        WHERE se.exercise_id IN (SELECT exercise_id FROM base WHERE exercise_id IS NOT NULL)
        GROUP BY se.exercise_id
    ),
    sp_self AS (
        -- One row per platform result of THIS expectation. The platform is the one saved on the
        -- result when it was written. Without one, it is the current platform of the collector, or
        -- the source itself for a result entered on behalf of a platform. The collectors join is
        -- tenant-correlated: the indexing sweep runs under an all-tenant scope (multi-tenancy v2),
        -- and built-in collectors share the same collector_id across tenants, so a bare sourceId
        -- join would attribute the security platform of another tenant.
        SELECT b.inject_expectation_id, b.inject_expectation_group, b.inject_expectation_id AS leaf_id,
               COALESCE(saved.asset_id::text,
                        CASE WHEN ier.inject_expectation_result_source_asset_id IS NULL
                             THEN c.collector_security_platform::text END,
                        a.asset_id::text) AS platform_id,
               ier.inject_expectation_result_score AS score,
               b.inject_expectation_expected_score AS expected_score,
               ier.inject_expectation_result_result AS result
        FROM base b
        JOIN inject_expectation_results ier ON b.inject_expectation_id = ier.inject_expectation_result_inject_expectation_id
        LEFT JOIN collectors c ON ier.inject_expectation_result_source_id = c.collector_id::text
                              AND c.tenant_id = b.tenant_id
        LEFT JOIN assets a ON ier.inject_expectation_result_source_id = a.asset_id::text
        LEFT JOIN assets saved ON ier.inject_expectation_result_source_asset_id = saved.asset_id::text
                              AND saved.tenant_id = b.tenant_id
    ),
    agent_security_platforms AS (
        -- Security platforms contributed by the LEAVES of the parent doc, scoped to the SAME
        -- expectation type and (when the parent is asset-level) the SAME asset - or (when the
        -- parent is asset-group-level) the SAME asset group - as the parent doc. The leaves are
        -- those of ExpectationBehavior.getLeaves: the agent-level children, and for an
        -- asset-group parent also each asset-level child whose asset has no agent-level
        -- expectation (an agentless asset is its own leaf: its results sit on the asset row, and
        -- the asset-group row carries only the rolled-up score). Keyed per parent expectation:
        -- joining only on inject_id would attribute every platform that returned any result for
        -- any expectation of the inject (e.g. blame a platform that detected for a prevention
        -- miss on another asset, or on an asset of another targeted group).
        SELECT b.inject_expectation_id, b.inject_expectation_group, child_ie.inject_expectation_id AS leaf_id,
               COALESCE(child_saved.asset_id::text,
                        CASE WHEN child_ier.inject_expectation_result_source_asset_id IS NULL
                             THEN child_c.collector_security_platform::text END,
                        child_a.asset_id::text) AS platform_id,
               child_ier.inject_expectation_result_score AS score,
               child_ie.inject_expectation_expected_score AS expected_score,
               child_ier.inject_expectation_result_result AS result
        FROM base b
        JOIN injects_expectations child_ie
          ON child_ie.inject_id = b.inject_id
         AND child_ie.user_id IS NULL
         AND child_ie.inject_expectation_type = b.inject_expectation_type
         AND (b.asset_id IS NULL OR child_ie.asset_id = b.asset_id)
         AND (b.asset_group_id IS NULL OR child_ie.asset_group_id = b.asset_group_id)
         AND (
           child_ie.agent_id IS NOT NULL
           OR (b.asset_id IS NULL AND b.asset_group_id IS NOT NULL
               AND child_ie.asset_id IS NOT NULL
               AND NOT EXISTS (
                 SELECT 1 FROM injects_expectations agent_ie
                 WHERE agent_ie.inject_id = child_ie.inject_id
                   AND agent_ie.agent_id IS NOT NULL
                   AND agent_ie.asset_id = child_ie.asset_id
                   AND agent_ie.inject_expectation_type = child_ie.inject_expectation_type)))
        JOIN inject_expectation_results child_ier ON child_ie.inject_expectation_id = child_ier.inject_expectation_result_inject_expectation_id
        LEFT JOIN collectors child_c ON child_ier.inject_expectation_result_source_id = child_c.collector_id::text
                                    AND child_c.tenant_id = b.tenant_id
        LEFT JOIN assets child_a ON child_ier.inject_expectation_result_source_id = child_a.asset_id::text
        LEFT JOIN assets child_saved ON child_ier.inject_expectation_result_source_asset_id = child_saved.asset_id::text
                                    AND child_saved.tenant_id = b.tenant_id
    ),
    sp_leaf_verdicts AS (
        -- Verdict of a platform on one leaf (an agent, or an agentless asset). An untested result
        -- (BaseInjectExpectation.UNTESTED_RESULT_PREFIX) is dropped: the platform had nothing to
        -- answer there. For a vulnerability, a confirmed finding wins over a clean or pending
        -- result, as in VulnerabilityBehavior.computeLeafScore.
        SELECT r.inject_expectation_id, r.inject_expectation_group, r.platform_id, r.leaf_id,
               CASE WHEN t.inject_expectation_type = 'VULNERABILITY'
                         AND bool_or(r.score < r.expected_score
                                     AND COALESCE(r.result, '') <> 'Expired') THEN FALSE
                    WHEN bool_or(r.score >= r.expected_score) THEN TRUE
                    WHEN bool_or(r.score IS NULL) THEN NULL
                    ELSE FALSE END AS succeeded
        FROM (SELECT * FROM sp_self UNION ALL SELECT * FROM agent_security_platforms) r
        JOIN base t ON t.inject_expectation_id = r.inject_expectation_id
        WHERE r.platform_id IS NOT NULL
          AND NOT (r.score IS NULL AND COALESCE(r.result, '') LIKE 'Untested%')
        GROUP BY r.inject_expectation_id, r.inject_expectation_group, t.inject_expectation_type,
                 r.platform_id, r.leaf_id
    ),
    sp_verdicts AS (
        -- Rollup of the leaves with the rule of the expectation: at least one (group) or all. Same
        -- rule at the asset and asset group levels, as in InjectExpectationUtils.computeChildrenScore.
        SELECT v.inject_expectation_id, v.platform_id,
               CASE WHEN v.inject_expectation_group THEN bool_or(v.succeeded IS TRUE)
                    ELSE bool_and(v.succeeded IS TRUE) END AS succeeded,
               CASE WHEN v.inject_expectation_group THEN bool_and(v.succeeded IS FALSE)
                    ELSE bool_or(v.succeeded IS FALSE) END AS failed
        FROM sp_leaf_verdicts v
        GROUP BY v.inject_expectation_id, v.inject_expectation_group, v.platform_id
    ),
    sp_agg AS (
        SELECT inject_expectation_id,
               array_agg(platform_id) AS security_platform_ids,
               array_agg(platform_id) FILTER (WHERE succeeded) AS succeeded_ids,
               array_agg(platform_id) FILTER (WHERE failed) AS failed_ids
        FROM sp_verdicts
        GROUP BY inject_expectation_id
    )
    SELECT b.inject_expectation_id, b.inject_expectation_name, b.inject_expectation_description, b.inject_expectation_type,
           b.inject_expectation_score, b.inject_expectation_expected_score, b.inject_expiration_time,
           b.inject_expectation_group, b.inject_expectation_created_at,
           b.inject_expectation_updated_at,
           b.exercise_id, b.inject_id, b.user_id, b.team_id, b.agent_id, b.asset_id, b.asset_group_id, b.tenant_id, b.inject_title,
           ta.tracking_sent_date,
           apa.attack_pattern_ids,
           da.domain_ids,
           sa.scenario_id,
           COALESCE(spa.security_platform_ids, ARRAY[]::text[]) AS security_platform_ids,
           COALESCE(spa.succeeded_ids, ARRAY[]::text[]) AS security_platform_succeeded_ids,
           COALESCE(spa.failed_ids, ARRAY[]::text[]) AS security_platform_failed_ids
    FROM base b
    LEFT JOIN ap_agg apa ON apa.injector_contract_id = b.contract_id AND apa.tenant_id = b.tenant_id
    LEFT JOIN dom_agg da ON da.injector_contract_id = b.contract_id AND da.tenant_id = b.tenant_id
    LEFT JOIN track_agg ta ON ta.inject_id = b.inject_id
    LEFT JOIN scen_agg sa ON sa.exercise_id = b.exercise_id
    LEFT JOIN sp_agg spa ON spa.inject_expectation_id = b.inject_expectation_id
    WHERE b.agent_id IS NULL
    ORDER BY b.inject_expectation_updated_at ASC
    """,
      nativeQuery = true)
  List<RawInjectExpectationIndexing> findForIndexing(
      @Param("from") Instant from, @Param("limit") int limit);

  /**
   * Retrieves a set of distinct inject IDs associated with the specified inject expectation IDs.
   *
   * @param expectationIds the set of inject expectation IDs to filter by
   * @return a set of distinct inject IDs linked to the given expectation IDs
   */
  @Query(
      """
      SELECT DISTINCT ie.inject.id
      FROM InjectExpectation ie
      WHERE ie.id IN :expectationIds
      """)
  Set<String> findDistinctInjectIdsByInjectExpectationIds(
      @Param("expectationIds") Set<String> expectationIds);
}

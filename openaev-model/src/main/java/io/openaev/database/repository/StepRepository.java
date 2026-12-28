package io.openaev.database.repository;

import io.openaev.database.model.Step;
import io.openaev.database.model.StepActionClass;
import io.openaev.database.model.StepStatus;
import jakarta.persistence.LockModeType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface StepRepository extends JpaRepository<Step, String> {

  /**
   * Reads a step under a row lock (SELECT ... FOR UPDATE), held until the caller's transaction
   * ends. Two READY requests for the same step then run one after the other, so the second sees
   * what the first committed (see ActionStep#isAlreadyRun). Only requests for the same step wait.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM Step s WHERE s.id = :id")
  Optional<Step> findForUpdateById(@Param("id") String id);

  // STEP TEMPLATE

  /**
   * Retrieves all {@link Step} entities in a workflow that are step template.
   *
   * @param workflowId the ID of the workflow to filter steps by
   * @return a list of steps template in the specified workflow
   */
  List<Step> findAllByStepTemplateIdIsNullAndWorkflowId(String workflowId);

  /**
   * Retrieves all {@link Step} entities that are step templates (filtered at the database level
   * instead of loading the whole table).
   *
   * @return a list of all step templates
   */
  List<Step> findAllByStepTemplateIdIsNull();

  /**
   * Retrieves a {@link Step} entity by its ID and status, ensuring it is not based on a step
   * template.
   *
   * @param stepId the ID of the step
   * @param status the status of the step
   * @return the matching step, or null if not found
   */
  Optional<Step> findByStepTemplateIdIsNullAndIdAndStatus(String stepId, StepStatus status);

  /**
   * Retrieves a {@link Step} entity by its ID and status, ensuring it is based on a step template.
   *
   * @param stepId the ID of the step
   * @param status the status of the step
   * @return the matching step, or null if not found
   */
  Step findByStepTemplateIdIsNotNullAndIdAndStatus(String stepId, StepStatus status);

  Optional<Step> findByIdAndStatus(String stepId, StepStatus status);

  /**
   * Counts the number of active steps in a workflow run.
   *
   * @param idWorkflowRun the ID of the workflow run
   * @return the count of active steps
   */
  @Query(
      value =
          "SELECT count(*) FROM Step WHERE workflow.id=:idWorkflowRun AND status in :activeStatus")
  int countActiveSteps(
      @Param("idWorkflowRun") String idWorkflowRun,
      @Param("activeStatus") List<StepStatus> activeStatus);

  /**
   * Counts the steps of every workflow of a simulation with the given status and action class,
   * created at or after {@code since}. JPQL, so a pending insert of the same transaction is flushed
   * first and counted.
   *
   * @param simulationId the ID of the simulation
   * @param status the step status to count
   * @param stepAction the step action class to count
   * @param since only steps created at or after this instant count
   * @return the count of matching steps
   */
  @Query(
      "SELECT count(s) FROM Step s WHERE s.workflow.simulation.id = :simulationId"
          + " AND s.status = :status AND s.stepAction = :stepAction"
          + " AND s.createdAt >= :since")
  long countBySimulationAndStatusAndActionSince(
      @Param("simulationId") String simulationId,
      @Param("status") StepStatus status,
      @Param("stepAction") StepActionClass stepAction,
      @Param("since") Instant since);

  /**
   * Counts the number of steps executed for a given step template in a workflow run.
   *
   * @param idWorkflowRun the ID of the workflow run
   * @param stepTemplateId the ID of the step template
   * @return the count of executed steps
   */
  @Query(
      value =
          "SELECT count(*) FROM steps WHERE step_workflow_id=:idWorkflowRun AND step_template_id=:stepTemplateId",
      nativeQuery = true)
  int countStepExecutedByStepTemplateIdAndWorkflowRunId(
      @Param("idWorkflowRun") String idWorkflowRun, @Param("stepTemplateId") String stepTemplateId);

  // STEP EXECUTED

  /**
   * Retrieves all executed {@link Step} entities for a given step template and workflow run.
   *
   * @param stepTemplateId the ID of the step template
   * @param idWorkflowRun the ID of the workflow run
   * @return a list of executed steps matching the criteria
   */
  @Query(
      value =
          "SELECT * FROM steps WHERE step_workflow_id=:idWorkflowRun AND step_template_id=:stepTemplateId",
      nativeQuery = true)
  List<Step> findAllStepExecutedByStepTemplateIdAndWorkflowRunId(
      @Param("stepTemplateId") String stepTemplateId, @Param("idWorkflowRun") String idWorkflowRun);

  /**
   * Retrieves all {@link Step} entities for a given step template and workflow.
   *
   * @param stepTemplateId the ID of the step template
   * @param idWorkflowRun the ID of the workflow
   * @return a list of steps matching the criteria
   */
  List<Step> findAllByStepTemplateIdAndWorkflowId(String stepTemplateId, String idWorkflowRun);

  /**
   * The marked steps of a template in a run created from one of {@code hashes} (the anti-replay
   * hash kept in their data): the only ones whose marking a lower input provenance can replace. An
   * unmarked step is already the least restrictive and is not read.
   */
  // Native: filters on keys of the step_data jsonb, which JPQL cannot express; read only.
  @Query(
      value =
          "SELECT * FROM steps WHERE step_workflow_id = :idWorkflowRun"
              + " AND step_template_id = :stepTemplateId"
              + " AND step_data ->> '_chaining_hash' = ANY(CAST(:hashes AS text[]))"
              + " AND step_data -> '_chaining_markings' IS NOT NULL",
      nativeQuery = true)
  List<Step> findMarkedByStepTemplateIdAndWorkflowIdAndHashes(
      @Param("stepTemplateId") String stepTemplateId,
      @Param("idWorkflowRun") String idWorkflowRun,
      @Param("hashes") String[] hashes);

  /**
   * Return the stepId associated to a given injectId if it exists.
   *
   * @param injectId the injectId for which we want the associated step
   * @return An optional filled with the stepId if found
   */
  @Query(
      value =
          """
      SELECT step_id
      FROM steps
      WHERE jsonb_path_exists(
        step_data,
        '$.** ? (@.inject_id == $id)',
        jsonb_build_object('id', to_jsonb(:injectId))
      )
      LIMIT 1
      """,
      nativeQuery = true)
  Optional<String> findStepIdByInjectId(@Param("injectId") String injectId);

  /**
   * Return the stepId associated to a given injectId if it exists and step active. Only the steps
   * of the workflows of the inject's simulation are searched: an inject of a non-chained simulation
   * or of an atomic test finds no workflow, so {@code steps} is not read.
   *
   * @param injectId the injectId for which we want the associated step
   * @param status the list of active step statuses to consider
   * @return An optional filled with the stepId if found
   */
  // Native: the inject link only lives in step_data; a read, no session side effect lost.
  @Query(
      value =
          """
      SELECT s.step_id
      FROM injects i
      JOIN workflows w ON w.workflow_simulation_id = i.inject_exercise
      JOIN steps s ON s.step_workflow_id = w.workflow_id
      WHERE i.inject_id = :injectId
      AND jsonb_path_exists(
        s.step_data,
        '$.** ? (@.inject_id == $id)',
        jsonb_build_object('id', to_jsonb(i.inject_id))
      ) and s.step_status::text in (:#{#status.![name()]})
      LIMIT 1
      """,
      nativeQuery = true)
  Optional<String> findStepIdActiveByInjectId(
      @Param("injectId") String injectId, @Param("status") List<StepStatus> status);

  /**
   * Reads the tenant a step belongs to from its own {@code tenant_id}, which is set from its
   * workflow when the row is written. Used to stamp the tenant on chaining update events (#6357). A
   * scalar projection of the foreign key: no entity or lazy association is loaded, so it needs no
   * open session, and {@code Step} carries no Hibernate filter. Empty when no such step exists or,
   * once {@code steps} is tenant-active, when the transaction's scope does not include its tenant.
   */
  @Query("SELECT s.tenant.id FROM Step s WHERE s.id = :stepId")
  Optional<String> findTenantIdByStepId(@Param("stepId") String stepId);

  /**
   * Return the injectId frozen in a step's data, if present. The engine writes it into {@code
   * step_data} at run ({@code InjectExecutionStep.setInjectId}), so the attack-path read can
   * resolve the "Action details" inject link from the durable step rather than storing it on the
   * frozen row.
   *
   * @param stepId the step whose data may carry an inject_id
   * @return an optional filled with the injectId if found
   */
  @Query(
      value =
          """
      SELECT jsonb_path_query_first(step_data, '$.**.inject_id') #>> '{}'
      FROM steps
      WHERE step_id = :stepId
      """,
      nativeQuery = true)
  Optional<String> findInjectIdByStepId(@Param("stepId") String stepId);

  /**
   * The same resolution as {@link #findInjectIdByStepId(String)} for many steps at once, as {@code
   * (stepId, injectId)} pairs. The attack-path graph read resolves the inject of every execution it
   * returns, so doing it row by row would be one query per visible execution. Steps whose data
   * carries no {@code inject_id} are filtered out rather than returned as null pairs.
   *
   * @param stepIds the steps whose data may carry an inject_id
   * @return one row per resolved step: {@code [stepId, injectId]}
   */
  @Query(
      value =
          """
      SELECT step_id, jsonb_path_query_first(step_data, '$.**.inject_id') #>> '{}' AS inject_id
      FROM steps
      WHERE step_id IN (:stepIds)
        AND jsonb_path_query_first(step_data, '$.**.inject_id') #>> '{}' IS NOT NULL
      """,
      nativeQuery = true)
  List<Object[]> findInjectIdsByStepIds(@Param("stepIds") Collection<String> stepIds);

  /**
   * Returns the step IDs associated with any of the given inject IDs in a single query.
   *
   * @param injectIds the inject IDs for which we want the associated steps
   * @param status the list of active step statuses to consider
   * @return set of step IDs that reference any of the given inject IDs
   */
  // Native: the inject link only lives in step_data; a read, no session side effect lost.
  @Query(
      value =
          """
      SELECT DISTINCT s.step_id
      FROM injects i
      JOIN workflows w ON w.workflow_simulation_id = i.inject_exercise
      JOIN steps s ON s.step_workflow_id = w.workflow_id
      WHERE i.inject_id IN (:injectIds)
      AND jsonb_path_exists(
        s.step_data,
        '$.** ? (@.inject_id == $id)',
        jsonb_build_object('id', to_jsonb(i.inject_id))
      ) and s.step_status::text in (:#{#status.![name()]})
      """,
      nativeQuery = true)
  Set<String> findStepIdsActiveByInjectIds(
      @Param("injectIds") Set<String> injectIds, @Param("status") List<StepStatus> status);

  // Native: the inject link only lives in step_data; a read, no session side effect lost.
  @Query(
      value =
          """
        SELECT DISTINCT s.step_id
        FROM injects_expectations ie
        JOIN injects i ON i.inject_id = ie.inject_id
        JOIN workflows w ON w.workflow_simulation_id = i.inject_exercise
        JOIN steps s ON s.step_workflow_id = w.workflow_id
        WHERE ie.inject_expectation_id IN (:expectationIds)
        AND jsonb_path_exists(
          s.step_data,
          '$.** ? (@.inject_id == $id)',
          jsonb_build_object('id', to_jsonb(i.inject_id))
        ) AND s.step_status::text in (:#{#status.![name()]})
        """,
      nativeQuery = true)
  Set<String> findStepIdsActiveByExpectationIds(
      @Param("expectationIds") Set<String> expectationIds,
      @Param("status") List<StepStatus> status);

  List<Step> findAllStepByWorkflow_IdAndStatusIn(String id, List<StepStatus> run);

  void deleteAllStepByWorkflow_IdAndStatusIn(String id, List<StepStatus> run);

  /**
   * Returns {@code true} if at least one executed step references the given step template within
   * the given workflow run.
   *
   * @param stepTemplateId the ID of the step template to check
   * @param workflowRunId the ID of the workflow run to scope the check
   * @return {@code true} if a matching step exists
   */
  boolean existsByStepTemplateIdAndWorkflowId(String stepTemplateId, String workflowRunId);

  /**
   * Whether a step template has not ended in a workflow run: one of its run steps is READY or RUN,
   * or one of its targets waits in the delay queue (held back by the rate limit). Both are read in
   * one statement: a delayed target the queue turns into a READY step between two reads would
   * otherwise be in neither.
   *
   * @param stepTemplateId the ID of the step template
   * @param workflowRunId the ID of the workflow run
   * @return {@code true} if the template has not ended in the run
   */
  @Query(
      value =
          """
      SELECT EXISTS (
               SELECT 1 FROM steps
               WHERE step_template_id = :stepTemplateId
                 AND step_workflow_id = :workflowRunId
                 AND step_status IN ('READY', 'RUN'))
          OR EXISTS (
               SELECT 1 FROM steps_delay_queue
               WHERE steps_delay_queue_step_template_id = :stepTemplateId
                 AND steps_delay_queue_workflow_run_id = :workflowRunId)
      """,
      nativeQuery = true)
  boolean existsUnfinishedByStepTemplateIdAndWorkflowRunId(
      @Param("stepTemplateId") String stepTemplateId, @Param("workflowRunId") String workflowRunId);

  /**
   * Returns {@code true} if the given step template has already spawned at least one run step
   * (READY/RUN/END) in any workflow run - i.e. it has been evaluated at least once. The idempotent
   * author guard uses this to tell a duplicate author of a still-pending template (collapse it)
   * apart from a deliberate re-run authored after the previous twin already executed (let it mint a
   * fresh template, even when the baked inject data is byte-identical).
   *
   * @param stepTemplateId the ID of the step template to check
   * @return {@code true} if at least one run step references this template
   */
  boolean existsByStepTemplateId(String stepTemplateId);

  /**
   * The tenant of the given workflow, if one of its steps references the given injector contract.
   * The tenant comes back from the same query instead of a separate workflow fetch, which would
   * introduce a circular dependency ({@code InjectorContractService} -> {@code WorkflowService} ->
   * ... -> {@code InjectorContractService}).
   *
   * <p>{@code step_data.inject_injector_contract} holds the serialized {@link
   * io.openaev.database.model.InjectorContract} for steps created through the chaining UI, but
   * legacy steps may only hold the contract ID as a plain string: both shapes are handled.
   *
   * <p>Native because it reads {@code step_data} through jsonb operators JPQL cannot express; it is
   * read-only, so no indexed, audited or streamed row is skipped. {@code workflows} and {@code
   * steps} are tenant-active, so the statement inspector scopes both tables to the transaction's
   * tenant scope; the statement also states its own tenant predicates: it answers only for a
   * workflow of one of {@code tenantIds}, the caller's scope, and reads only the steps of the
   * workflow's own tenant. Do not return this value to a client.
   *
   * @param workflowId the ID of the workflow whose steps are inspected
   * @param injectorContractId the injector contract ID to look for
   * @param tenantIds the tenants the caller reads in; a workflow of another tenant answers nothing
   * @return the workflow's tenant id if it is one of {@code tenantIds} and references the contract,
   *     empty otherwise
   */
  @Query(
      value =
          """
        SELECT w.tenant_id
        FROM workflows w
        WHERE w.workflow_id = :workflowId
          AND w.tenant_id IN (:tenantIds)
          AND EXISTS (
            SELECT 1
            FROM steps s
            WHERE s.step_workflow_id = w.workflow_id
              AND s.tenant_id = w.tenant_id
              AND (
                (jsonb_typeof(s.step_data -> 'inject_injector_contract') = 'object'
                  AND s.step_data -> 'inject_injector_contract' ->> 'injector_contract_id' = :injectorContractId)
                OR
                (jsonb_typeof(s.step_data -> 'inject_injector_contract') = 'string'
                  AND s.step_data ->> 'inject_injector_contract' = :injectorContractId)
              )
          )
        """,
      nativeQuery = true)
  Optional<String> findWorkflowTenantIdIfReferencesInjectorContract(
      @Param("workflowId") String workflowId,
      @Param("injectorContractId") String injectorContractId,
      @Param("tenantIds") Collection<String> tenantIds);

  /** The injector contract a step template runs, from either shape of its JSON data. */
  /** The TEMPLATE steps of the tenant, resolved through their workflow's scenario or simulation. */
  String TEMPLATE_STEPS_OF_TENANT =
      """
      SELECT s.* FROM steps s
      JOIN workflows w ON w.workflow_id = s.step_workflow_id
      LEFT JOIN scenarios sc ON sc.scenario_id = w.workflow_scenario_id
      LEFT JOIN exercises e ON e.exercise_id = w.workflow_simulation_id
      WHERE s.step_status = 'TEMPLATE'
        AND s.step_template_id IS NULL
        AND COALESCE(sc.tenant_id, e.tenant_id) = :tenantId
      """;

  String STEP_CONTRACT_ID =
      """
      (CASE jsonb_typeof(s.step_data -> 'inject_injector_contract')
        WHEN 'object' THEN s.step_data -> 'inject_injector_contract' ->> 'injector_contract_id'
        WHEN 'string' THEN s.step_data ->> 'inject_injector_contract'
      END)""";

  /** The step templates of the tenant's scenario logic maps: simulations keep what they ran. */
  String SCENARIO_STEP_TEMPLATES =
      """
      FROM steps s
      JOIN workflows w ON w.workflow_id = s.step_workflow_id
      JOIN scenarios sc ON sc.scenario_id = w.workflow_scenario_id
      WHERE s.step_status = 'TEMPLATE' AND s.step_template_id IS NULL AND sc.tenant_id = :tenantId""";

  /**
   * Returns the TEMPLATE steps (authored logic-map nodes) of the given tenant whose frozen {@code
   * step_data} references any of the given injector contract ids.
   *
   * <p>Unlike regular injects, a chaining step has NO foreign key to its injector contract - the
   * contract lives only as a JSON snapshot inside {@code step_data}, so there is nothing for the
   * database {@code ON DELETE CASCADE} to act on. This query is the JSONB counterpart used to
   * cascade-clean those steps when their contract / payload is deleted from the threat arsenal.
   * Both serialized shapes are matched: the full contract object (UI steps, {@code
   * inject_injector_contract.injector_contract_id}) and the legacy plain-string contract id.
   *
   * <p>Tenant scoping is mandatory here: {@code InjectorContract} has a composite {@code (id,
   * tenant_id)} key and the default contracts are provisioned id-for-id into every tenant, so the
   * same contract id string legitimately exists in several tenants at once. The tenant is matched
   * explicitly in the SQL. It is resolved through the owning workflow's scenario or simulation
   * ({@code COALESCE} - a workflow is attached to exactly one of the two), which gives the same
   * value as the step's own {@code tenant_id}, since that column is set from the owner when the row
   * is written. A workflow attached to neither is unreachable from any tenant UI and is
   * deliberately left alone rather than risk sweeping another tenant's graph.
   *
   * <p>Scoped to TEMPLATE steps on purpose: RUN steps carry immutable execution history and must
   * survive their contract's deletion, mirroring the TEMPLATE-only rule of {@code
   * WorkflowScopeRuleCascadeListener}. The canonical {@code step_status = 'TEMPLATE'} check is the
   * primary guard; the redundant {@code step_template_id IS NULL} belt guarantees an orphaned run
   * artifact with a null template link can never be mistaken for an authored node.
   *
   * @param injectorContractIds the deleted injector contract ids to look for
   * @param tenantId the tenant whose logic maps are swept (the tenant the contract was deleted in)
   * @return the matching TEMPLATE steps (empty when the input is empty)
   */
  @Query(
      value = TEMPLATE_STEPS_OF_TENANT + " AND " + STEP_CONTRACT_ID + " IN (:injectorContractIds)",
      nativeQuery = true)
  List<Step> findTemplateStepsByInjectorContractIds(
      @Param("injectorContractIds") Collection<String> injectorContractIds,
      @Param("tenantId") String tenantId);

  /** The same TEMPLATE steps, except those of finished or canceled simulations. */
  // Native: the contract id is read from the jsonb step data; read-only, no side effect lost.
  @Query(
      value =
          TEMPLATE_STEPS_OF_TENANT
              + " AND (e.exercise_id IS NULL OR e.exercise_status NOT IN ('FINISHED', 'CANCELED'))"
              + " AND "
              + STEP_CONTRACT_ID
              + " IN (:injectorContractIds)",
      nativeQuery = true)
  List<Step> findTemplateStepsByTenantIdAndInjectorContractIdsOutsideEndedSimulations(
      @Param("tenantId") String tenantId,
      @Param("injectorContractIds") Collection<String> injectorContractIds);

  /**
   * The TEMPLATE steps of the tenant whose inject content still holds a plaintext cloud secret.
   * Same tenant resolution as {@link #findTemplateStepsByInjectorContractIds}.
   */
  // Native: a text match on the step_data jsonb, which JPQL cannot express. Read-only, so no
  // listener side effect is lost.
  @Query(
      value =
          """
        SELECT s.* FROM steps s
        JOIN workflows w ON w.workflow_id = s.step_workflow_id
        LEFT JOIN scenarios sc ON sc.scenario_id = w.workflow_scenario_id
        LEFT JOIN exercises e ON e.exercise_id = w.workflow_simulation_id
        WHERE s.step_status = 'TEMPLATE'
          AND s.step_template_id IS NULL
          AND COALESCE(sc.tenant_id, e.tenant_id) = :tenantId
          AND (CAST(s.step_data -> 'inject_content' AS text) LIKE '%aws_secret_access_key%'
            OR CAST(s.step_data -> 'inject_content' AS text) LIKE '%azure_client_secret%'
            OR CAST(s.step_data -> 'inject_content' AS text) LIKE '%gcp_service_account_json%'
            OR CAST(s.step_data -> 'inject_content' AS text) LIKE '%gcp_service_account_key%')
      """,
      nativeQuery = true)
  List<Step> findTemplateStepsWithLegacyCloudSecrets(@Param("tenantId") String tenantId);

  /** The scenario step templates running this injector contract. */
  // Native: the contract is read from the step's JSON data; a read, no session side effect lost.
  @Query(
      value =
          "SELECT s.* "
              + SCENARIO_STEP_TEMPLATES
              + " AND "
              + STEP_CONTRACT_ID
              + " = :injectorContractId",
      nativeQuery = true)
  List<Step> findScenarioTemplatesByTenantIdAndInjectorContractId(
      @Param("tenantId") String tenantId, @Param("injectorContractId") String injectorContractId);

  /** The steps among the given ids that belong to the given tenant. */
  @NotNull
  List<Step> findAllByIdInAndTenantId(@NotNull Collection<String> ids, @NotNull String tenantId);

  /**
   * The steps among the given ids that belong to the given tenant. Refuses a null id list, as
   * {@code findAllById} does.
   */
  @NotNull
  default List<Step> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }
}

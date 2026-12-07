package io.openaev.scheduler.jobs;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Step;
import io.openaev.database.model.StepDelayQueue;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.StepDelayQueueRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.rest.exception.ChainingException;
import io.openaev.service.chaining.StepDelayQueueService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Tests for {@link QueueChainingJob}, now opening its top-level transaction through {@link
 * io.openaev.context.TenantScopedTransaction} (with the {@code allTenants()} intention, since
 * {@code popNextPerWorkflowRun()} claims delay-queue entries across every tenant) instead of a raw
 * {@code TransactionTemplate}.
 *
 * <p>Deliberately NOT {@code @Transactional}: the job opens its own top-level transaction, whose
 * {@code execute} refuses to run inside an active one (same reasoning as {@link
 * AtomicTestingExecutionJobTest}). Everything is committed or rolled back by the job itself, so
 * each test sweeps its own rows in {@link #cleanup()}.
 */
@SpringBootTest
class QueueChainingJobTest extends IntegrationTest {

  @Autowired private QueueChainingJob job;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private StepComposer stepComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private StepDelayQueueRepository stepDelayQueueRepository;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private StepRepository stepRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantScopedTransaction tenantTx;

  @Autowired private EntityManager entityManager;
  @MockitoSpyBean private StepService stepService;
  @MockitoSpyBean private WorkflowService workflowService;
  @MockitoSpyBean private StepDelayQueueService stepDelayQueueService;

  private final List<String> committedTenantIds = new ArrayList<>();

  @AfterEach
  void cleanup() {
    stepDelayQueueRepository.deleteAll(stepDelayQueueRepository.findAll());
    // Workflow FKs (scenario_id) must be cleared before the scenario itself is deleted.
    workflowRepository.deleteAll(
        workflowRepository.findAllById(
            workflowComposer.generatedItems.stream().map(Workflow::getId).toList()));
    stepRepository.deleteAll(
        stepRepository.findAllById(stepComposer.generatedItems.stream().map(Step::getId).toList()));
    scenarioRepository.deleteAll(
        scenarioRepository.findAllById(
            scenarioComposer.generatedItems.stream().map(Scenario::getId).toList()));
    workflowComposer.reset();
    stepComposer.reset();
    scenarioComposer.reset();
    tenantRepository.deleteAllById(committedTenantIds);
    committedTenantIds.clear();
  }

  private StepDelayQueue persistDueDelayQueueEntry(Workflow workflowRun) {
    return persistDueDelayQueueEntry(workflowRun, ScenarioFixture.getScenario());
  }

  private StepDelayQueue persistDueDelayQueueEntry(Workflow workflowRun, Scenario scenario) {
    Step stepTemplate = StepFixture.getDefaultStepTemplate();
    // A workflow must reference a simulation OR a scenario (chk_workflow_simulation_or_scenario).
    // A scenario-backed run has no simulation: the job runs the entry in the tenant the entry
    // names.
    Workflow persistedWorkflowRun =
        workflowComposer
            .forWorkflow(workflowRun)
            .withStep(stepComposer.forStep(stepTemplate))
            .withScenario(scenarioComposer.forScenario(scenario))
            .persist()
            .get();

    StepDelayQueue entry =
        StepDelayQueue.builder()
            .input("{}")
            .now(Instant.now())
            .goal(Instant.now().minusSeconds(60))
            .delay(0L)
            .stepTemplate(stepTemplate)
            .workflowRun(persistedWorkflowRun)
            .build();
    return stepDelayQueueRepository.save(entry);
  }

  @Test
  @DisplayName("an uncaught failure while processing a popped entry rolls back the whole pop batch")
  void given_processing_failure_should_roll_back_the_pop() throws Exception {
    // Arrange: the job reads the tenant from the entry, so the rollback is provoked by a processing
    // failure injected in the step service.
    Workflow scenarioBackedRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    StepDelayQueue dueEntry = persistDueDelayQueueEntry(scenarioBackedRun);
    doThrow(new IllegalStateException("processing blew up"))
        .when(stepService)
        .createReadySteps(any(), any(), any());

    // Act & Assert: the exception escapes the job's top-level transaction uncaught ...
    assertThatThrownBy(() -> job.execute(null)).isInstanceOf(IllegalStateException.class);

    // ... which rolls back the DELETE...RETURNING pop: the entry is not lost, it stays queued for
    // the next tick, exactly as before the job was moved onto TenantScopedTransaction. Read in the
    // scope the next tick pops it in.
    assertThat(
            tenantTx.execute(
                TxCtx.allTenants(), () -> stepDelayQueueRepository.findById(dueEntry.getId())))
        .isPresent();
  }

  @Test
  @DisplayName(
      "an entry popped without a ready step evaluates its workflow run once the pop is committed")
  void given_entryPoppedWithoutReadyStep_should_evaluateItsRunAfterCommit() throws Exception {
    // Arrange: a step that depends on the entry's template (DEPEND_ON) waits while the entry is
    // queued; once it is gone without a step, nothing else would evaluate the run again
    Workflow scenarioBackedRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    StepDelayQueue dueEntry = persistDueDelayQueueEntry(scenarioBackedRun);
    String runId = dueEntry.getWorkflowRun().getId();
    doReturn(List.of()).when(stepService).createReadySteps(any(), any(), any());
    AtomicBoolean entryGoneWhenEvaluated = new AtomicBoolean();
    doAnswer(
            invocation -> {
              entryGoneWhenEvaluated.set(!stepDelayQueueRepository.existsById(dueEntry.getId()));
              return invocation.getArgument(0);
            })
        .when(workflowService)
        .evaluateWorkflowProgress(any());

    // Act
    job.execute(null);

    // Assert
    verify(workflowService).evaluateWorkflowProgress(argThat(run -> runId.equals(run.getId())));
    assertThat(entryGoneWhenEvaluated).isTrue();
  }

  @Test
  @DisplayName("an entry whose ready step cannot be published evaluates its run after commit")
  void given_readyStepNotPublished_should_evaluateItsRunAfterCommit() throws Exception {
    // Arrange: publishing ends the step and throws; no READY event follows to wake its dependents
    Workflow scenarioBackedRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    StepDelayQueue dueEntry = persistDueDelayQueueEntry(scenarioBackedRun);
    String runId = dueEntry.getWorkflowRun().getId();
    doReturn(List.of(new Step())).when(stepService).createReadySteps(any(), any(), any());
    doThrow(new ChainingException("broker down")).when(stepService).enqueueReadySteps(any(), any());
    doAnswer(invocation -> invocation.getArgument(0))
        .when(workflowService)
        .evaluateWorkflowProgress(any());

    // Act
    job.execute(null);

    // Assert
    verify(workflowService).evaluateWorkflowProgress(argThat(run -> runId.equals(run.getId())));
  }

  @Test
  @DisplayName("an entry popped with ready steps leaves the evaluation to their events")
  void given_entryPoppedWithReadySteps_should_notEvaluate() throws Exception {
    // Arrange
    Workflow scenarioBackedRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    persistDueDelayQueueEntry(scenarioBackedRun);
    doReturn(List.of(new Step())).when(stepService).createReadySteps(any(), any(), any());
    doNothing().when(stepService).enqueueReadySteps(any(), any());

    // Act
    job.execute(null);

    // Assert
    verify(workflowService, never()).evaluateWorkflowProgress(any());
  }

  @Test
  @DisplayName("an empty delay queue is a no-op under the allTenants() top-level transaction")
  void given_no_due_entry_should_not_fail() {
    // Arrange: nothing due in the queue.

    // Act & Assert: opening the top-level transaction with the allTenants() intention and finding
    // nothing to pop must not throw.
    assertThatCode(() -> job.execute(null)).doesNotThrowAnyException();
  }

  @Nested
  @DisplayName("Tenant scope of a pass")
  class TenantScopeOfAPass {

    @Test
    @DisplayName("Entries of two tenants in one pass each run in the tenant the entry names")
    void given_entriesOfTwoTenantsInOnePass_should_runEachInItsEntryTenant() throws Exception {
      // Arrange: both runs are scenario-backed, one in the default tenant and one in another. The
      // entries share the pass's transaction, so the second one is scoped after the first one
      // narrowed the scope to its own tenant.
      Tenant otherTenant = persistTenant();
      String otherRunId = persistDueEntryOf(otherTenant).getWorkflowRun().getId();
      String defaultRunId =
          persistDueDelayQueueEntry(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
              .getWorkflowRun()
              .getId();
      Map<String, String> scopeOfRun = new HashMap<>();
      doAnswer(
              invocation -> {
                Workflow run = invocation.getArgument(1);
                scopeOfRun.put(
                    run.getId(),
                    (String)
                        entityManager
                            .createNativeQuery(
                                "SELECT coalesce(current_setting('app.current_tenants', true), '')")
                            .getSingleResult());
                return List.of(new Step());
              })
          .when(stepService)
          .createReadySteps(any(), any(), any());
      doNothing().when(stepService).enqueueReadySteps(any(), any());

      // Act
      job.execute(null);

      // Assert: each entry reads in the scope of its own tenant
      assertThat(scopeOfRun)
          .containsEntry(otherRunId, otherTenant.getId())
          .containsEntry(defaultRunId, Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName(
        "An entry whose run names no owner runs in the tenant the entry names, next to the others")
    void given_entryWhoseRunNamesNoOwner_should_runEveryEntryInItsOwnTenant() throws Exception {
      // Arrange: the schema refuses a workflow with no simulation and no scenario, so the state is
      // built on the popped entry: its run carries the same id and neither owner. The entry's own
      // tenant column is the only place left to name its tenant.
      Tenant otherTenant = persistTenant();
      String strippedRunId = persistDueEntryOf(otherTenant).getWorkflowRun().getId();
      String defaultRunId =
          persistDueDelayQueueEntry(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
              .getWorkflowRun()
              .getId();
      doAnswer(
              invocation -> {
                @SuppressWarnings("unchecked")
                List<StepDelayQueue> popped = (List<StepDelayQueue>) invocation.callRealMethod();
                for (StepDelayQueue entry : popped) {
                  if (strippedRunId.equals(entry.getWorkflowRun().getId())) {
                    Workflow runWithoutOwner = new Workflow();
                    runWithoutOwner.setId(strippedRunId);
                    runWithoutOwner.setStatus(WorkflowStatus.RUN);
                    entry.setWorkflowRun(runWithoutOwner);
                  }
                }
                return popped;
              })
          .when(stepDelayQueueService)
          .popNextToProcess();
      Map<String, String> scopeOfRun = new HashMap<>();
      doAnswer(
              invocation -> {
                Workflow run = invocation.getArgument(1);
                scopeOfRun.put(
                    run.getId(),
                    (String)
                        entityManager
                            .createNativeQuery(
                                "SELECT coalesce(current_setting('app.current_tenants', true), '')")
                            .getSingleResult());
                return List.of(new Step());
              })
          .when(stepService)
          .createReadySteps(any(), any(), any());
      doNothing().when(stepService).enqueueReadySteps(any(), any());

      // Act
      job.execute(null);

      // Assert: both ran, each in its entry's tenant, and neither is queued again
      assertThat(scopeOfRun)
          .containsEntry(strippedRunId, otherTenant.getId())
          .containsEntry(defaultRunId, Tenant.DEFAULT_TENANT_UUID);
      assertThat(tenantTx.execute(TxCtx.allTenants(), () -> stepDelayQueueRepository.findAll()))
          .isEmpty();
    }

    private Tenant persistTenant() {
      Tenant tenant =
          tenantRepository.save(
              TenantFixture.getTenant(
                  "queue-chaining-" + UUID.randomUUID().toString().substring(0, 8)));
      committedTenantIds.add(tenant.getId());
      return tenant;
    }

    private StepDelayQueue persistDueEntryOf(Tenant tenant) {
      Scenario scenario = ScenarioFixture.getScenario();
      scenario.setTenant(tenant);
      return persistDueDelayQueueEntry(
          WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN), scenario);
    }
  }
}

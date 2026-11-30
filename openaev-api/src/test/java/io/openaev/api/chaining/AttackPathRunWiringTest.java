package io.openaev.api.chaining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.api.chaining.dto.StepsCreateInput;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.executors.Executor;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathIds;
import io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService;
import io.openaev.service.attackpath.ingestion.AttackPathFindingIngestionService;
import io.openaev.service.chaining.ConditionService;
import io.openaev.service.chaining.StepEvent;
import io.openaev.service.chaining.StepEventService;
import io.openaev.utils.ConditionUtils;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutorFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * End-to-end wiring contract: driving the real {@code InjectExecutionStep.run(step)} drives the
 * attack-path ingestion, closing the inference gap that no test crossed the whole chain (step run
 * -> {@code recordAttackPathExecution} -> {@code onRun} -> persisted rows). The onRun level itself
 * is covered by {@link
 * io.openaev.service.attackpath.ingestion.AttackPathIngestionTenantAttributionTest}; this adds only
 * the run-level non-fatal try/catch behavior that lives in {@code InjectExecutionStep}.
 *
 * <p>Reproduces production: the run executes in a transaction scoped to the step's resolved tenant
 * (the chaining worker opens it from the step before calling {@code run}, and {@code
 * getInjectFromDataStep} reads the tenant-active {@code injector_contract} in it), the only mocked
 * agent-facing brick is {@code Executor}, and the rows are read back through raw JDBC. {@code run}
 * is {@code @Transactional}; the ingestion's {@code onRun} re-scopes to the inject's tenant in a
 * REQUIRES_NEW transaction that commits independently, so the test is deliberately NOT
 * {@code @Transactional} (a rolled-back test transaction would hide that independent commit). The
 * "no ambient scope" resilience is an onRun property, covered at that level by {@code
 * AttackPathIngestionTenantAttributionTest}. {@code injectService} is a spy so its real {@code
 * getAgentsAndAgentlessAssetsByInject} resolution stays live while {@code createInject} is stubbed
 * to hand the run a fully-built fixture inject.
 */
// @WithMockUser provides the user the fixture setup needs (creating the tenant + persisting the
// endpoint/contract). The run then executes under that tenant scope, as the worker does.
// Relies on Quartz being off in the test configuration: InjectsFinalizationJob would fire at
// second 30 of every minute and call the spied
// InjectService from a scheduler thread; a tick landing while setUp stubs the spy takes the
// pending stubbing (WrongTypeOfReturnValue), createInject stays real and W4 finds no row. The
// class drives InjectExecutionStep and StepEventService directly and needs no scheduled job.
@io.openaev.utils.mockUser.WithMockUser(isAdmin = true)
@DisplayName("attack path: a chaining run drives the ingestion (run-level wiring)")
class AttackPathRunWiringTest extends IntegrationTest {

  // Spy, not mock: tenant provisioning (createTenantWithCurrentUser) uses the real injectorContract
  // resolution; a full mock returns null and NPEs on getPayload() during provisioning.
  @MockitoSpyBean private InjectorContractService injectorContractService;
  @MockitoBean private UserService userService;
  @MockitoBean private ConditionService conditionService;
  @MockitoBean private ConditionUtils conditionUtils;
  @MockitoBean private Executor executor;

  // Spies, not full mocks: the real resolution (injectService) and the real ingestion
  // (attackPathIngestion) must run; only createInject / the throw-for-W3 are stubbed.
  @MockitoSpyBean private InjectService injectService;
  @MockitoSpyBean private AttackPathExecutionIngestionService attackPathIngestion;

  // Mocked: this test only checks that update() drives the copy; the copy itself
  // is covered by AttackPathFindingIngestionServiceTest.
  @MockitoBean private AttackPathFindingIngestionService attackPathFindingIngestion;

  @Autowired private InjectExecutionStep injectExecutionStep;
  @Autowired private StepEventService stepEventService;
  @Autowired private StepRepository stepRepository;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private DataSource dataSource;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private ExecutorFixture executorFixture;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private TenantScopedTransaction tenantTx;

  private JdbcTemplate jdbc;
  private Tenant tenant;
  private Endpoint endpoint;
  private Agent agent;
  private Inject fixtureInject;
  private Payload commandPayload;
  private String injectInputJson;
  private String persistedWorkflowId;
  private String resolvableInjectorId;
  private String resolvableContractId;

  @BeforeEach
  void setUp() throws Exception {
    jdbc = new JdbcTemplate(dataSource);
    tenant = tenantHelper.createTenantWithCurrentUser("ap-run-wiring");

    InjectorContract implantContract = InjectorContractFixture.createImplantInjectorContract();
    implantContract.setTenant(tenant);
    // The setUp runs outside any transaction, so its committed fixtures are written inside the
    // scope of the tenant they belong to.
    tenantTx.execute(
        TxCtx.forTenant(tenant.getId()),
        () -> {
          // A committed injector + contract so the create/ready pipeline resolves the step data
          // to a valid inject before createInject swaps in the fixture. Separate from the
          // transient contract the fixture inject carries (which drives the resolution under test).
          Injector resolvableInjector = InjectorFixture.createDefaultPayloadInjector();
          resolvableInjector.setTenantId(tenant.getId());
          resolvableInjector = injectorRepository.save(resolvableInjector);
          implantContract.addInjector(resolvableInjector);
          InjectorContract resolvableContract = injectorContractRepository.save(implantContract);
          resolvableInjector.linkContract(resolvableContract);
          injectorRepository.save(resolvableInjector);
          resolvableInjectorId = resolvableInjector.getId();
          resolvableContractId = resolvableContract.getId();

          // Persist the agent-backed endpoint under the tenant (as the ingestion tenant test does):
          // the fixture must be committed so the run's read-only resolution sees it.
          agent =
              AgentFixture.createDefaultAgentSession(
                  executorFixture.getDefaultExecutor(tenant.getId()));
          agent.setTenant(tenant);
          endpoint =
              endpointComposer
                  .forEndpoint(EndpointFixture.createEndpoint())
                  .withTenant(tenant)
                  .withAgent(agentComposer.forAgent(agent))
                  .persist()
                  .get();

          // A committed Command payload for the fixture contract: prepareGetStatusPayloadFromInject
          // re-fetches it by id in run(); the COMMAND branch needs a present payload (empty -> no
          // rows).
          commandPayload =
              payloadComposer
                  .forPayload(PayloadFixture.createDefaultCommand())
                  .withTenant(tenant)
                  .persist()
                  .get();
        });

    // InjectInput (DTO) form, ids as strings. The create/ready pipeline turns this into the real
    // step data (contract as an object) that run()'s getInjectFromDataStep deserializes.
    injectInputJson =
        String.format(
            """
            {
              "type": "inject",
              "inject_title": "crackmapexec",
              "inject_description": "",
              "inject_injector_contract": "%s",
              "inject_injector": "%s",
              "inject_content": { "obfuscator": "plain-text" },
              "inject_depends_on": [],
              "inject_depends_duration": 0,
              "inject_teams": [],
              "inject_assets": [ "%s" ],
              "inject_asset_groups": [],
              "inject_documents": [],
              "inject_all_teams": false,
              "inject_country": null,
              "inject_city": null,
              "inject_tags": [],
              "inject_enabled": true
            }
            """,
            resolvableContractId, resolvableInjectorId, endpoint.getId());

    fixtureInject = buildFixtureInject();
    // Spy stub: createInject hands run() the fully-built fixture inject; the real
    // getAgentsAndAgentlessAssetsByInject resolution (the behaviour under test) stays live.
    doReturn(fixtureInject).when(injectService).createInject(any());
    doReturn(false).when(injectService).canApplyTargetType(any(), any());
    doReturn(new User()).when(userService).currentUser();
    doReturn(new InjectStatus()).when(executor).directExecute(any());
  }

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM attackpath_execution WHERE attackpath_execution_simulation_id = ?",
        "SIM-WIRING");
    // Remove the committed workflow_run (steps cascade on the FK) seeded by the consumer tests.
    if (persistedWorkflowId != null) {
      jdbc.update("DELETE FROM workflows WHERE workflow_id = ?", persistedWorkflowId);
    }
    // The tenant-active FKs are ON DELETE CASCADE (e.g. injectors_contracts.tenant_id -> tenants,
    // migration V4_88), so deleting the tenant removes the committed contract, injector, payload,
    // agent and endpoint in one shot.
    tenantHelper.deleteCommittedTenants(tenant.getId());
  }

  @Test
  @DisplayName("W1 — run() drives the ingestion and the row lands under the inject's tenant")
  void wiringFiresAndRowLandsUnderTheInjectTenant() throws Exception {
    runInTenantScope(readyStep());

    String rowId =
        AttackPathIds.executionNode(fixtureInject.getId(), endpoint.getId(), agent.getId());
    assertThat(rawTenantOf(rowId))
        .as("run() must have driven recordAttackPathExecution -> onRun -> persist")
        .isEqualTo(tenant.getId());
    verify(executor).directExecute(any());
  }

  @Test
  @DisplayName("W3 — a throwing ingestion is swallowed: run() still returns and the executor runs")
  void ingestionFailureIsNonFatal() throws Exception {
    doThrow(new RuntimeException("boom")).when(attackPathIngestion).onRun(any(), any(), any());

    assertThat(runInTenantScope(readyStep())).isPresent();
    verify(executor).directExecute(any());
    assertThat(rawRowCount())
        .as("a failed ingestion writes nothing but does not fail the run")
        .isZero();
  }

  @Test
  @DisplayName(
      "W4 — #6357 consumer: handleReadyStepEvent scopes the run to the EVENT's tenant with no ambient"
          + " scope; the v1 @Filter contract resolves and the row lands")
  void consumerScopesRunToEventTenantWithoutAmbientScope() throws Exception {
    Step committedStep = persistCommittedReadyStep();
    // The real chaining worker carries NO tenant scope: the fix must restore it from the event, not
    // from an ambient ThreadLocal. Clear it so a regression that drops the propagation goes red
    // (the
    // v1 injector_contract read would resolve under the default tenant and find nothing).
    TenantContext.clearCurrentTenant();

    stepEventService.handleReadyStepEvent(
        StepEvent.builder().stepId(committedStep.getId()).tenantId(tenant.getId()).build());

    String rowId =
        AttackPathIds.executionNode(fixtureInject.getId(), endpoint.getId(), agent.getId());
    // A present row proves getInjectFromDataStep resolved the tenant-B contract under the scope the
    // consumer set from the event (a run that could not resolve it throws before onRun and writes
    // nothing). onRun stamps the tenant from the inject, hence == tenant.getId().
    assertThat(rawTenantOf(rowId))
        .as("consumer must scope run() to the event tenant so the v1 contract resolves")
        .isEqualTo(tenant.getId());
  }

  @Test
  @DisplayName(
      "W5 — #6357 isolation: an event carrying the WRONG tenant cannot resolve the tenant-B contract,"
          + " so the run writes no row")
  void consumerWithWrongEventTenantResolvesNothing() throws Exception {
    Step committedStep = persistCommittedReadyStep();
    TenantContext.clearCurrentTenant();

    // The default tenant is not tenant B: its scope cannot see the committed injector_contract, so
    // getInjectFromDataStep finds nothing and the run ends before onRun. Proves the scoping is a
    // real
    // tenant boundary, not an always-on write.
    stepEventService.handleReadyStepEvent(
        StepEvent.builder()
            .stepId(committedStep.getId())
            .tenantId(Tenant.DEFAULT_TENANT_UUID)
            .build());

    assertThat(rawRowCount())
        .as("a wrong-tenant event must not resolve the contract nor write a row")
        .isZero();
  }

  @Test
  @DisplayName(
      "W6 — #6357 producer: the tenant projections resolve the run tenant from a real graph (no lazy,"
          + " any thread)")
  void tenantProjectionsResolveTheRunTenant() throws Exception {
    Step committedStep = persistCommittedReadyStep();
    // The producers run on scheduler/queue threads with NO tenant scope: clear TenantContext so
    // this
    // proves the projections are context-free (not silently relying on the ambient v1
    // tenantFilter).
    TenantContext.clearCurrentTenant();

    // The producer stamps events with these projections (the step and workflow rows' own tenant).
    // Assert they resolve the tenant on a real graph regardless of ambient scope.
    // steps and workflows are tenant-active: the projections follow the scope of the transaction
    // they run in, which every producer sets to the run's own tenant.
    TxCtx scope = TxCtx.forTenant(tenant.getId());
    assertThat(
            tenantTx.execute(
                scope, () -> stepRepository.findTenantIdByStepId(committedStep.getId())))
        .as("step row tenant projection")
        .contains(tenant.getId());
    assertThat(
            tenantTx.execute(
                scope, () -> workflowRepository.findTenantIdByWorkflowId(persistedWorkflowId)))
        .as("workflow row tenant projection")
        .contains(tenant.getId());
  }

  @Test
  @DisplayName("W7 — update() drives the findings copy")
  void updateDrivesTheFindingsCopy() {
    // update() resolves the inject from the step's inject_id; hand it the fixture, and give the
    // step
    // just the inject_id its data needs. update() does more than drive the copy (status/output
    // formatting), so a downstream throw on the bare fixture is swallowed: only the copy wiring is
    // under test here, and it runs right after the inject is resolved.
    doReturn(fixtureInject).when(injectService).inject(any());
    Step stepRun = new Step();
    stepRun.setId("step-update-wiring");
    stepRun.setData("{\"inject_id\":\"" + fixtureInject.getId() + "\"}");

    updateInTenantScope(stepRun);
    verify(attackPathFindingIngestion).copyFindings(any(), any());

    updateInTenantScope(stepRun);
    verify(attackPathFindingIngestion, times(2)).copyFindings(any(), any());
  }

  // Handed to run() in memory (via the createInject stub) with contract + exercise attached. The
  // resolution then runs on the executor-backed contract; the agent's own endpoint is source and
  // target. Same shape as the onRun tenant test's fixture.
  private Inject buildFixtureInject() {
    Injector injector = new Injector();
    injector.setName("OpenAEV Implant");
    injector.setType("openaev_implant");
    Exercise exercise = new Exercise();
    exercise.setId("SIM-WIRING");
    Inject inject = new Inject();
    inject.setId("inj-run-wiring");
    inject.setTitle("crackmapexec");
    inject.setExercise(exercise);
    inject.setInjector(injector);
    inject.setInjectorContract(contract());
    inject.setAssets(java.util.List.of(endpoint));
    inject.setTenant(tenant);
    return inject;
  }

  // Executor-backed contract carrying the committed Command payload. It must be committed, not
  // transient: prepareGetStatusPayloadFromInject re-fetches it by id in run(). No endpoint-typed
  // argument, so the row id is the agent's own endpoint (executionNode(injectId, endpoint, agent)).
  private InjectorContract contract() {
    InjectorContract contract = new InjectorContract();
    contract.setNeedsExecutor(true);
    contract.setPayload(commandPayload);
    contract.setExternalId("contract-run-wiring");
    return contract;
  }

  // Builds the READY step through the real create -> ready pipeline (like InjectExecutionStepTest),
  // so its data is production step data (contract as an object, simulation attached) that run()'s
  // getInjectFromDataStep expects. Hand-writing it is brittle; the pipeline is the source of truth.
  // createInject then swaps the deserialized inject for the fixture.
  private Step readyStep() throws Exception {
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    Exercise templateSimulation = ExerciseFixture.createDefaultExercise();
    templateSimulation.setTenant(tenant);
    workflowTemplate.setSimulation(templateSimulation);
    InjectInput injectInput = new ObjectMapper().readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput stepInput =
        InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Step stepTemplate = createTemplateInTransaction(stepInput, workflowTemplate);
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    Step ready =
        injectExecutionStep
            .ready(stepTemplate, "{\"input\":\"do defined\"}", workflowRun)
            .orElseThrow();
    // A saved ready step takes its workflow's tenant; this one stays in memory, so it takes the
    // tenant its run is scoped to.
    ready.setTenant(tenant);
    return ready;
  }

  // Commits the READY step (its workflow_run and its TEMPLATE step) so the consumer's
  // findById(stepId) resolves it - create/ready build transient steps (the production persistence
  // is
  // QueueChainingService's job). steps.step_workflow_id is NOT NULL, so the workflow_run is
  // committed first; step_template_id is an FK to steps and setGlobalInformation dereferences
  // step.getStepTemplate().getId(), so the template step is committed too. The IT is not
  // @Transactional, so each save auto-commits and is visible to the primitive's REQUIRES_NEW tx.
  private Step persistCommittedReadyStep() throws Exception {
    // workflows carries a check constraint (simulation OR scenario); attach a committed simulation.
    // It is only there to satisfy the FK/constraint - run() uses the fixture inject's own exercise.
    Exercise simulation =
        exerciseComposer
            .forExercise(ExerciseFixture.createDefaultExercise())
            .withTenant(tenant)
            .persist()
            .get();
    Workflow workflow = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    workflow.setSimulation(simulation);
    Workflow workflowRun = workflowRepository.save(workflow);
    persistedWorkflowId = workflowRun.getId();

    InjectInput injectInput = new ObjectMapper().readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput stepInput =
        InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Step template = createTemplateInTransaction(stepInput, workflowRun);
    template.setWorkflow(workflowRun);
    template.setLimitExecution(0);
    template = stepRepository.save(template);

    Step ready =
        injectExecutionStep
            .ready(template, "{\"input\":\"do defined\"}", workflowRun)
            .orElseThrow();
    ready.setWorkflow(workflowRun);
    ready.setLimitExecution(0);
    return stepRepository.save(ready);
  }

  // Authoring (InjectExecutionStep.create -> stepData) now verifies the injector contract exists
  // under a pessimistic share lock (#7418), which requires an active transaction - production
  // always
  // calls create() from a @Transactional StepService method. This IT is deliberately NOT
  // @Transactional (see the class javadoc), so wrap just the authoring call in a transaction scoped
  // to the
  // tenant, the same way production does; the returned template is transient and persisted
  // afterwards.
  private Step createTemplateInTransaction(
      StepsCreateInput.StepInput stepInput, Workflow workflow) {
    return tenantTx.execute(
        TxCtx.forTenant(tenant.getId()),
        () -> {
          try {
            return injectExecutionStep.create(stepInput, workflow).orElseThrow();
          } catch (ChainingException e) {
            throw new IllegalStateException(e);
          }
        });
  }

  // run() is @Transactional and reads tenant-active rows: the worker calls it inside a transaction
  // scoped to the step's tenant.
  private Optional<Step> runInTenantScope(Step step) {
    return tenantTx.execute(
        TxCtx.forTenant(tenant.getId()),
        () -> {
          try {
            return injectExecutionStep.run(step);
          } catch (ChainingException e) {
            throw new IllegalStateException(e);
          }
        });
  }

  private String rawTenantOf(String rowId) {
    return jdbc.query(
        "SELECT tenant_id FROM attackpath_execution WHERE attackpath_execution_id = ?",
        rs -> rs.next() ? rs.getString(1) : null,
        rowId);
  }

  private Integer rawRowCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM attackpath_execution WHERE attackpath_execution_simulation_id = ?",
        Integer.class,
        "SIM-WIRING");
  }

  /** Runs update() in the scope of the run's tenant, as the queue consumer that calls it does. */
  private void updateInTenantScope(Step stepRun) {
    try {
      tenantTx.execute(
          TxCtx.forTenant(tenant.getId()),
          () -> {
            try {
              return injectExecutionStep.update(stepRun);
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
    } catch (Exception ignored) {
      // downstream of the copy call; irrelevant here
    }
  }
}

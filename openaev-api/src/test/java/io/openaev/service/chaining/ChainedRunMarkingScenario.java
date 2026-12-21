package io.openaev.service.chaining;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.IntegrationTest;
import io.openaev.api.chaining.InjectExecutionStep;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.ChainingMappedType;
import io.openaev.database.model.Command;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.MappingType;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingPaths;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.database.repository.WorkflowScopeRuleRepository;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.exception.ChainingException;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathGraphService;
import io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.ConditionFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutorFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.ConditionComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * The shared fixtures of the chained-run marking tests (#8555, #9975): a RED and a GREEN asset,
 * their readers, a simulation launched by the RED user, and the engine steps the tests chain on the
 * real components, in the order the engine runs them. The injectors, the executors and the HTTP
 * layer are not reproduced: a reader's request is a {@code TxCtx} transaction under their
 * authentication, as in {@code ChainedRunDispatchParityTest}.
 *
 * <p>Deliberately NOT {@code @Transactional}: each step opens its own transaction, like the engine.
 */
abstract class ChainedRunMarkingScenario extends IntegrationTest {

  /** One marking path: the ids sorted, as the engine stores them. */
  protected static List<String> path(String... ids) {
    return MarkingPaths.single(List.of(ids)).paths().getFirst();
  }

  static final String PORT = "445";
  static final String SECOND_PORT = "8080";
  static final String DISCOVERED_IP = "10.0.0.5";

  // The remediation mapping is Enterprise-gated; the graph reads the gate unconditionally.
  @MockitoBean EnterpriseEditionService enterpriseEditionService;

  @Autowired RequestOf requestOf;
  @Autowired TenantIsolationTestHelper tenantHelper;
  @Autowired TenantScopedTransaction tenantTx;
  @Autowired InjectExecutionStep injectExecutionStep;
  @Autowired ConditionService conditionService;
  @Autowired WorkflowStateService workflowStateService;
  @Autowired AttackPathExecutionIngestionService ingestionService;
  @Autowired AttackPathGraphService graphService;
  @Autowired AttackPathExecutionRepository executionRepository;
  @Autowired WorkflowRepository workflowRepository;
  @Autowired WorkflowScopeRuleRepository workflowScopeRuleRepository;
  @Autowired ExerciseRepository exerciseRepository;
  @Autowired MarkingClearanceCacheManager clearanceCache;
  @Autowired ExecutorFixture executorFixture;
  @Autowired DataSource dataSource;
  @Autowired MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired EndpointComposer endpointComposer;
  @Autowired AgentComposer agentComposer;
  @Autowired UserComposer userComposer;
  @Autowired TenantGroupComposer tenantGroupComposer;
  @Autowired ExerciseComposer exerciseComposer;
  @Autowired WorkflowComposer workflowComposer;
  @Autowired StepComposer stepComposer;
  @Autowired ConditionComposer conditionComposer;

  JdbcTemplate jdbc;
  String tenantId;
  String tlpGreen;
  String tlpRed;
  Endpoint green;
  Endpoint red;
  User greenReader;
  User redReader;
  String workflowId;
  String simulationId;

  /** The three steps of the chain, as the engine readies them, and the row each one recorded. */
  record Chain(Step discovery, Step consumer, Step control) {}

  record Rows(String discovery, String consumer, String control) {}

  @BeforeEach
  void seedARedAndAGreenAssetAndTheirReaders() throws Exception {
    jdbc = new JdbcTemplate(dataSource);
    tenantId = tenantHelper.createTenant("inherited-marking-" + UUID.randomUUID()).getId();
    String[] groupIds = new String[2];
    inTenant(
        () -> {
          // Orders above the seeded 10..50 band so a fixture never ties with a default.
          tlpGreen = marking(80);
          tlpRed = marking(90);
          green = endpointWithAnAgent("green");
          red = endpointWithAnAgent("red");
          TenantGroupComposer.Composer greenGroup = group("green");
          TenantGroupComposer.Composer redGroup = group("red");
          greenReader = reader("green", greenGroup);
          redReader = reader("red", redGroup);
          groupIds[0] = greenGroup.get().getId();
          groupIds[1] = redGroup.get().getId();
          return null;
        });
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)", groupIds[0], tlpGreen);
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)", groupIds[1], tlpGreen);
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)", groupIds[1], tlpRed);
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        new String[] {tlpGreen},
        green.getId());
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?", new String[] {tlpRed}, red.getId());
    clearanceCache.evictForUser(greenReader.getId());
    clearanceCache.evictForUser(redReader.getId());

    // The RED user launches the simulation: only a launcher cleared for the RED asset gets a row
    // written for it, so this is the run in which the RED branch exists at all.
    inTenant(
        () -> {
          Exercise simulation = ExerciseFixture.createDefaultExercise();
          simulation.setLaunchedBy(redReader);
          ExerciseComposer.Composer simulationComposed =
              exerciseComposer.forExercise(simulation).withTenant(new Tenant(tenantId));
          Workflow workflow =
              workflowComposer
                  .forWorkflow(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
                  .withSimulation(simulationComposed)
                  .persist()
                  .get();
          allow(workflow, green);
          allow(workflow, red);
          workflowId = workflow.getId();
          simulationId = simulationComposed.get().getId();
          return null;
        });
  }

  @AfterEach
  void cleanup() {
    tenantHelper.deleteCommittedTenants(tenantId);
    for (User reader : List.of(greenReader, redReader)) {
      jdbc.update("DELETE FROM users WHERE user_id = ?", reader.getId());
      clearanceCache.evictForUser(reader.getId());
    }
  }

  // -- The chain --

  /** The step that discovered port 445 syncs it under the marking it holds. */
  void syncPortUnder(Step discovery, Workflow run) {
    syncPortUnder(discovery, run, PORT);
  }

  void syncPortUnder(Step step, Workflow run, String port) {
    JsonObject output = new JsonObject();
    JsonArray ports = new JsonArray();
    ports.add(port);
    output.add("Port", ports);
    workflowStateService.syncState(
        output,
        Map.of("Port", ChainingMappedType.primitive(PrimitiveType.Port)),
        run,
        ChainingMarkings.fromJson(step.getData()));
  }

  /** The batches of a step that consumes a port from the global state through a mapper. */
  List<ConditionService.ExecutionBatch> consumingAPort(Step template, Workflow run) {
    Condition portMapper = new Condition();
    portMapper.setType(ConditionType.MAPPER);
    portMapper.setMappingType(MappingType.GLOBAL);
    portMapper.setKeyTypes(List.of(PrimitiveType.Port));
    return conditionService.prepareInputsForStepExecution(template, run, List.of(portMapper));
  }

  /** The batches of {@code batches} that consume {@code port}. */
  static List<ConditionService.ExecutionBatch> consuming(
      List<ConditionService.ExecutionBatch> batches, String port) {
    return batches.stream()
        .filter(
            batch ->
                port.equals(
                    JsonParser.parseString(batch.inputString())
                        .getAsJsonObject()
                        .get("Port")
                        .getAsString()))
        .toList();
  }

  /** A persisted step template with one filter, "port = 445", and no mapper. */
  Step templateGatedOnPort445(Workflow run) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setWorkflow(run);
    StepComposer.Composer composed = stepComposer.forStep(template).persist();
    Condition filter = ConditionFixture.getDefaultCondition(PrimitiveType.Port, PORT);
    filter.setWorkflowId(run.getId());
    conditionComposer.forCondition(filter).withStep(composed).persist();
    return template;
  }

  List<ConditionService.ExecutionBatch> checkCondition(Step template, Workflow run) {
    try {
      return conditionService.checkCondition(template, run, "{}");
    } catch (ChainingException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * What the engine does for the three steps: expands the target, syncs the output of the first
   * one, builds the batch of the consumer from that state, and readies each step.
   */
  Chain runTheChain() {
    return inTenant(
        () -> {
          Workflow run = workflow();
          Step discovery = ready(run, "discovery", red, List.of(noInput()));

          // The RED step discovers a port: its output is stored under the marking it holds.
          syncPortUnder(discovery, run);

          // A later step consumes the port, and runs on the GREEN asset.
          Step consumerTemplate = template("consumer");
          Step consumer =
              ready(run, consumerTemplate, green, consumingAPort(consumerTemplate, run));

          Step control = ready(run, "control", green, List.of(noInput()));
          return new Chain(discovery, consumer, control);
        });
  }

  static ConditionService.ExecutionBatch noInput() {
    return new ConditionService.ExecutionBatch("{}", List.of(), null);
  }

  Step ready(
      Workflow run, String name, Endpoint target, List<ConditionService.ExecutionBatch> batches) {
    return ready(run, template(name), target, batches);
  }

  Step ready(
      Workflow run, Step template, Endpoint target, List<ConditionService.ExecutionBatch> batches) {
    return readyBatch(
        run,
        template,
        injectExecutionStep.expandTargetBatches(batches, run, template).stream()
            .filter(batch -> target.getId().equals(assetTargetOf(batch)))
            .findFirst()
            .orElseThrow());
  }

  Step readyBatch(Workflow run, Step template, ConditionService.ExecutionBatch batch) {
    Step step;
    try {
      step =
          injectExecutionStep
              .ready(template, batch.inputString(), run)
              .orElseThrow(() -> new IllegalStateException("the step was not readied"));
    } catch (ChainingException e) {
      throw new IllegalStateException(e);
    }
    step.setId("step-" + UUID.randomUUID());
    return step;
  }

  Step template(String name) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setId("template-" + name + "-" + UUID.randomUUID());
    return template;
  }

  /** The asset a batch targets, or null when it targets a raw IP. */
  static String assetTargetOf(ConditionService.ExecutionBatch batch) {
    JsonObject target = targetOf(batch);
    return "ASSET".equals(target.get("type").getAsString())
        ? target.get("assetId").getAsString()
        : null;
  }

  /** The raw IP a batch targets, or null when it targets an asset. */
  static String manualTargetOf(ConditionService.ExecutionBatch batch) {
    JsonObject target = targetOf(batch);
    return "MANUAL".equals(target.get("type").getAsString())
        ? target.get("manual").getAsString()
        : null;
  }

  static JsonObject targetOf(ConditionService.ExecutionBatch batch) {
    return JsonParser.parseString(batch.inputString()).getAsJsonObject().getAsJsonObject("_target");
  }

  /** Records the attack-path row of each step, as a step that runs does, and returns their ids. */
  Rows record(Chain chain) {
    runOn(chain.discovery(), red);
    runOn(chain.consumer(), green);
    runOn(chain.control(), green);
    return new Rows(rowOf(chain.discovery()), rowOf(chain.consumer()), rowOf(chain.control()));
  }

  void runOn(Step step, Endpoint target) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setId("template-of-" + step.getId());
    step.setStepTemplate(template);

    Endpoint endpoint = entityManager.find(Endpoint.class, target.getId());
    Exercise simulation = exerciseRepository.findById(simulationId).orElseThrow();

    Command command = (Command) PayloadFixture.createDefaultCommand();
    command.setName("scan");
    InjectorContract contract = InjectorContractFixture.createDefaultInjectorContract();
    contract.setNeedsExecutor(true);
    contract.setPayload(command);

    Inject inject = InjectFixture.getDefaultInject();
    inject.setId("inject-" + UUID.randomUUID());
    inject.setExercise(simulation);
    inject.setTenant(new Tenant(tenantId));
    inject.setTitle("scan");
    inject.setInjectorContract(contract);
    inject.setAssets(List.of(endpoint));

    ingestionService.onRun(inject, step, "scan");
  }

  String rowOf(Step step) {
    return executionRepository.findByStepIdAndTenantId(step.getId(), tenantId).getFirst().getId();
  }

  /** Records the row of a single step, and returns its id. */
  String record(Step step, Endpoint target) {
    runOn(step, target);
    return rowOf(step);
  }

  /** The rows of the simulation, read raw: no clearance applies. */
  int rowCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM attackpath_execution WHERE attackpath_execution_simulation_id = ?",
        Integer.class,
        simulationId);
  }

  Object detailOf(String rowId) {
    return graphService.executionDetail(simulationId, rowId);
  }

  // -- Helpers --

  Workflow workflow() {
    return workflowRepository.findById(workflowId).orElseThrow();
  }

  void allow(Workflow workflow, Endpoint asset) {
    workflowScopeRuleRepository.save(
        WorkflowScopeRule.builder()
            .tenant(new Tenant(tenantId))
            .workflow(workflow)
            .selectedMode(ScopeRuleSelectedMode.ALLOWLIST)
            .ruleSource(ScopeRuleSource.ASSET)
            .valueType(ScopeRuleValueType.ASSET_ID)
            .ruleValue(asset.getId())
            .build());
  }

  String marking(int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get()
        .getId();
  }

  Endpoint endpointWithAnAgent(String name) {
    Endpoint endpoint =
        EndpointFixture.createEndpoint("inherited-marking-" + name + "-" + UUID.randomUUID());
    Agent agent =
        AgentFixture.createDefaultAgentSession(executorFixture.getDefaultExecutor(tenantId));
    agent.setId("agent-" + name + "-" + UUID.randomUUID());
    agent.setAsset(endpoint);
    agent.setExecutedByUser("agent-" + name);
    return endpointComposer
        .forEndpoint(endpoint)
        .withTenant(new Tenant(tenantId))
        .withAgent(agentComposer.forAgent(agent))
        .persist()
        .get();
  }

  TenantGroupComposer.Composer group(String name) {
    return tenantGroupComposer
        .forGroup(
            TenantGroupFixture.getGroup("inherited-marking-" + name + "-" + UUID.randomUUID()))
        .withTenant(new Tenant(tenantId));
  }

  User reader(String name, TenantGroupComposer.Composer group) {
    return userComposer
        .forUser(
            UserFixture.getUser(
                "Reader", name, "reader-" + name + "-" + UUID.randomUUID() + "@openaev.io"))
        .withGroup(group)
        .persist()
        .get();
  }

  /** A request transaction: its scope comes from the {@link TxCtx} argument, as in the API. */
  public static class RequestOf {
    @Transactional(rollbackFor = Exception.class)
    public <T> T run(TxCtx ctx, Supplier<T> work) {
      return work.get();
    }
  }

  /**
   * Runs {@code work} in the transaction of an HTTP request made by {@code reader}: the aspect
   * reads the {@link TxCtx} and sets the tenant scope and the reader's own clearance.
   */
  <T> T inRequestOf(User reader, Supplier<T> work) {
    Authentication previous = SecurityContextHolder.getContext().getAuthentication();
    SecurityContextHolder.getContext()
        .setAuthentication(UserService.buildAuthenticationToken(reader));
    try {
      return requestOf.run(TxCtx.forTenant(tenantId), work);
    } finally {
      SecurityContextHolder.getContext().setAuthentication(previous);
    }
  }

  <T> T inTenant(Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }
}

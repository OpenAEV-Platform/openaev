package io.openaev.api.chaining;

import static io.openaev.database.model.InjectorContract.AVAILABLE_EXPECTATIONS;
import static io.openaev.database.model.InjectorContract.IS_PREDEFINED_EXPECTATION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.openaev.IntegrationTest;
import io.openaev.api.chaining.dto.ConditionCreateInput;
import io.openaev.api.chaining.dto.StepsCreateInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.execution.ExecutionContext;
import io.openaev.execution.ExecutionContextService;
import io.openaev.execution.ExecutionExecutorException;
import io.openaev.execution.UnexecutableInjectException;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.form.InjectDocumentInput;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.output.AgentsAndAssetsAgentless;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.ExerciseTeamUserService;
import io.openaev.service.InjectExpectationService;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathIds;
import io.openaev.service.attackpath.ingestion.AttackPathExecutionIngestionService;
import io.openaev.service.chaining.ConditionService;
import io.openaev.service.chaining.ScopeService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.ConditionUtils;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.helpers.InjectTestHelper;
import jakarta.persistence.EntityManager;
import java.util.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionTemplate;

@Transactional
// documents is v2-active: the run-path document resolution (getInjectFromDataStep) is scoped by the
// statement inspector under the run's tenant scope. The attachment
// tests below arm the inspector and set that scope with setScopeOnCurrentTransaction, mirroring how
// the production queue run (TenantScopedTransaction.forTenant) scopes the same JPQL query.
public class InjectExecutionStepTest extends IntegrationTest {

  @MockitoBean private InjectorContractService injectorContractService;
  @MockitoBean private UserService userService;
  @MockitoBean private InjectService injectService;
  @MockitoBean private ConditionService conditionService;
  @MockitoBean private ConditionUtils conditionUtils;
  @MockitoBean private io.openaev.executors.Executor executor;
  @MockitoBean private ScopeService scopeService;
  @MockitoBean private ExerciseTeamUserService exerciseTeamUserService;
  @MockitoBean private ExecutionContextService executionContextService;
  @MockitoBean private InjectExpectationService injectExpectationService;
  @MockitoBean private TenantUserService tenantUserService;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired InjectExecutionStep injectExecutionStep;
  @Autowired AttackPathExecutionIngestionService attackPathExecutionIngestionService;
  ObjectMapper mapper = new ObjectMapper();
  @Autowired private InjectTestHelper injectTestHelper;
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;
  String injectInputJson;
  InjectorContract injectorContractSaved;
  Asset savedAsset;

  @BeforeEach
  void beforeEach() throws Exception {
    Injector injector = InjectorFixture.createDefaultPayloadInjector();
    Injector injectorSaved = injectorRepository.save(injector);

    InjectorContract injectorContract = InjectorContractFixture.createImplantInjectorContract();
    injectorContract.addInjector(injectorSaved);
    injectorContractSaved = injectorContractRepository.save(injectorContract);
    injectorSaved.linkContract(injectorContractSaved);
    injectorRepository.save(injectorSaved);

    doReturn(injectorContractSaved)
        .when(injectorContractService)
        .injectorContractInTenant(any(), eq(injectorContractSaved.getTenant().getId()));
    doReturn(new User()).when(userService).currentUser();
    doReturn(false).when(injectService).canApplyTargetType(any(), any());
    doReturn(new InjectStatus()).when(executor).directExecute(any());
    // Every user is a member of the inject's tenant unless a test says otherwise
    doAnswer(invocation -> usersOfIds(invocation.getArgument(1)))
        .when(tenantUserService)
        .findMembers(any(), anyList());

    doAnswer(
            invocation -> {
              Inject inject = invocation.getArgument(0);
              return injectRepository.save(inject);
            })
        .when(injectService)
        .createInject(any(Inject.class));

    // UPDATE STEP:
    Inject injectExecuted = new Inject();
    injectExecuted.setId("INJECT-ID");

    injectExecuted.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));

    ExecutionTrace executionTrace = new ExecutionTrace();
    executionTrace.setStatus(ExecutionTraceStatus.EXECUTED);

    Agent agent = AgentFixture.createDefaultAgentService();

    executionTrace.setAgent(agent);
    executionTrace.setMessage("{\"test\": \"testValue\"}");

    InjectStatus injectStatus = new InjectStatus();
    injectStatus.addTrace(executionTrace);

    injectExecuted.setStatus(injectStatus);
    doReturn(injectExecuted).when(injectService).inject(any());
    doReturn(injectExecuted).when(injectService).findInjectOrNull(any());
    Asset asset = AssetFixture.createDefaultAsset("AssetTest");
    asset = injectTestHelper.forceSaveAsset(asset);
    savedAsset = asset;

    // Mock scope service: return the saved asset so that hasAssetTargets = true in run()
    doReturn(List.of(savedAsset)).when(scopeService).getValidAssets(any());
    doReturn(ScopeService.ManualTargets.NONE)
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(any(), any());

    injectInputJson =
        """
            {
                                                "type": "inject",
                                                "inject_title": "whoami",
                                                "inject_description": "",
                                                "inject_injector_contract": "%s",
                                                "inject_injector": "%s",
                                                "inject_content": {
                                                  "expectations": [
                                                    {
                                                      "expectation_type": "PREVENTION",
                                                      "expectation_name": "Prevention",
                                                      "expectation_description": null,
                                                      "expectation_score": 100,
                                                      "expectation_expectation_group": false,
                                                      "expectation_expiration_time": 21600
                                                    },
                                                    {
                                                      "expectation_type": "DETECTION",
                                                      "expectation_name": "Detection",
                                                      "expectation_description": null,
                                                      "expectation_score": 100,
                                                      "expectation_expectation_group": false,
                                                      "expectation_expiration_time": 21600
                                                    }
                                                  ],
                                                  "obfuscator": "plain-text",
                                                    "file": "c:\\\\programdata\\\\microsoft\\\\drm\\\\182.bat"
                                            },
                                                "inject_depends_on": [],
                                                "inject_depends_duration": 100,
                                                "inject_teams": [],
                                                "inject_assets": [
                                                    "%s"
                                                ],
                                                "inject_asset_groups": [],
                                                "inject_documents": [],
                                                "inject_all_teams": false,
                                                "inject_country": null,
                                                "inject_city": null,
                                                "inject_tags": [],
                                                "inject_enabled": true
            }
            """
            .formatted(
                injectorContractSaved.getId(),
                injectorContractSaved.getInjectors().stream().findFirst().orElseThrow().getId(),
                asset.getId());
  }

  @Test
  void given_mapperInput_should_updateContractPayloadArguments() {
    // Arrange
    Step step = new Step();
    step.setId("step-1");
    step.setInput("{\"IPv4\":\"10.10.10.10\"}");

    ObjectNode contentNode = mapper.createObjectNode();
    contentNode.put("target_ip", "0.0.0.0");
    contentNode.put("file", "script.bat");

    Condition mapperCondition = new Condition();
    mapperCondition.setType(ConditionType.MAPPER);
    mapperCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
    mapperCondition.setKey("target_ip");

    doReturn(List.of(mapperCondition)).when(conditionService).findAllConditionsByStepId("step-1");
    doReturn(true).when(conditionUtils).isMapperCondition(mapperCondition);

    // Act
    com.fasterxml.jackson.databind.node.ObjectNode updated =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "updateContentWithInputs", step, contentNode);

    // Assert
    assertNotNull(updated);
    assertEquals("10.10.10.10", updated.get("target_ip").asText());
    assertEquals("script.bat", updated.get("file").asText());
  }

  @Test
  void
      given_scopeWithSubnetAndExpandedValues_whenExpandTargetBatches_thenManualTargetsUseExpandedHosts() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    List<ConditionService.ExecutionBatch> batches =
        List.of(new ConditionService.ExecutionBatch("{}", List.of(), null));

    doReturn(List.of()).when(scopeService).getValidAssets("workflow-1");
    doReturn(
            new ScopeService.ManualTargets(
                List.of(),
                List.of("192.168.10.0/26", "192.168.10.1", "192.168.10.2", "example.org"),
                Map.of()))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());

    Step stepTemplate = new Step();

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(batches, workflowRun, stepTemplate);

    // Assert
    assertEquals(3, expanded.size());
    List<String> resolvedManualTargets =
        expanded.stream()
            .map(ConditionService.ExecutionBatch::inputString)
            .map(JsonParser::parseString)
            .map(JsonElement::getAsJsonObject)
            .map(json -> json.getAsJsonObject("_target"))
            .map(target -> target.get("manual").getAsString())
            .toList();
    assertTrue(resolvedManualTargets.contains("192.168.10.1"));
    assertTrue(resolvedManualTargets.contains("192.168.10.2"));
    assertTrue(resolvedManualTargets.contains("example.org"));
    assertFalse(resolvedManualTargets.contains("192.168.10.0/26"));
  }

  private static Condition mapper(String key, String value) {
    Condition mapper = new Condition();
    mapper.setType(ConditionType.MAPPER);
    mapper.setKey(key);
    mapper.setValue(value);
    return mapper;
  }

  private static ConditionService.ExecutionBatch mapperBatch(String key, String value) {
    return new ConditionService.ExecutionBatch(
        "{}", List.of(mapper(key, value)), key + "=" + value);
  }

  /** A batch of several mappers, its combo hash made of their values. */
  private static ConditionService.ExecutionBatch mapperBatch(Condition... mappers) {
    String hash =
        Arrays.stream(mappers)
            .map(m -> m.getKey() + "=" + m.getValue())
            .collect(java.util.stream.Collectors.joining("&"));
    return new ConditionService.ExecutionBatch("{}", List.of(mappers), hash);
  }

  private void scopeWithManualTargets(String... values) {
    doReturn(List.of()).when(scopeService).getValidAssets("workflow-1");
    doReturn(new ScopeService.ManualTargets(List.of(), List.of(values), Map.of()))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());
  }

  private static Set<String> hashesOf(List<ConditionService.ExecutionBatch> batches) {
    return batches.stream()
        .map(ConditionService.ExecutionBatch::hash)
        .collect(java.util.stream.Collectors.toSet());
  }

  @Test
  void given_poolGrowingThroughATargetFeedingMapper_should_keepTheHashOfEachTarget() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    Step stepTemplate = new Step();
    doReturn(List.of()).when(scopeService).getValidAssets("workflow-1");
    doReturn(new ScopeService.ManualTargets(List.of(), List.of("10.0.0.1"), Map.of()))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());
    List<ConditionService.ExecutionBatch> firstRound =
        injectExecutionStep.expandTargetBatches(
            List.of(mapperBatch("targets", "1.1.1.1")), workflowRun, stepTemplate);
    doReturn(new ScopeService.ManualTargets(List.of(), List.of("10.0.0.1", "10.0.0.2"), Map.of()))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());

    // Act
    List<ConditionService.ExecutionBatch> secondRound =
        injectExecutionStep.expandTargetBatches(
            List.of(mapperBatch("targets", "1.1.1.1"), mapperBatch("targets", "2.2.2.2")),
            workflowRun,
            stepTemplate);

    // Assert
    assertEquals(Set.of(":10.0.0.1"), hashesOf(firstRound));
    assertEquals(Set.of(":10.0.0.1", ":10.0.0.2"), hashesOf(secondRound));
    assertEquals(2, secondRound.size());
  }

  @Test
  void given_combosDifferingOnANonTargetMapper_should_runEachComboOnTheTarget() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    doReturn(List.of()).when(scopeService).getValidAssets("workflow-1");
    doReturn(new ScopeService.ManualTargets(List.of(), List.of("10.0.0.1"), Map.of()))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(mapperBatch("port", "80"), mapperBatch("port", "443")),
            workflowRun,
            new Step());

    // Assert: the combo hashes are kept as they are, so a run keeps the hashes it committed
    assertEquals(Set.of("port=80:10.0.0.1", "port=443:10.0.0.1"), hashesOf(expanded));
  }

  @Test
  void given_combosDifferingOnATargetAndAnotherMapper_should_runEachOtherValueOncePerTarget() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    scopeWithManualTargets("10.0.0.1", "10.0.0.2");

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(
                mapperBatch(mapper("targets", "1.1.1.1"), mapper("port", "80")),
                mapperBatch(mapper("targets", "2.2.2.2"), mapper("port", "80")),
                mapperBatch(mapper("targets", "1.1.1.1"), mapper("port", "443"))),
            workflowRun,
            new Step());

    // Assert: one batch per (port, target), never two with the same hash
    assertEquals(4, expanded.size());
    assertEquals(4, hashesOf(expanded).size());
  }

  @Test
  void given_externalInjectorMapperOnACustomAssetField_should_keepEachCombo() {
    // Arrange: a field the expansion does not overwrite stays in the executed content
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    scopeWithManualTargets("10.0.0.1");
    Step stepTemplate = new Step();
    stepTemplate.setData(
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-scan",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"scan_assets\\",\\"type\\":\\"asset\\"}]}"}}
        """);

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(mapperBatch("scan_assets", "a"), mapperBatch("scan_assets", "b")),
            workflowRun,
            stepTemplate);

    // Assert
    assertEquals(Set.of("scan_assets=a:10.0.0.1", "scan_assets=b:10.0.0.1"), hashesOf(expanded));
  }

  @Test
  void given_payloadStepMapperOnTargets_should_keepEachCombo() {
    // Arrange: the expansion of a payload step sets its asset, never its content
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    Endpoint endpoint = new Endpoint();
    endpoint.setId("endpoint-1");
    doReturn(List.of(endpoint)).when(scopeService).getValidAssets("workflow-1");
    Step stepTemplate = new Step();
    stepTemplate.setData(
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-payload",
        "injector_contract_payload":{"payload_type":"Command"}}}
        """);

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(mapperBatch("targets", "a"), mapperBatch("targets", "b")),
            workflowRun,
            stepTemplate);

    // Assert
    assertEquals(Set.of("targets=a:endpoint-1", "targets=b:endpoint-1"), hashesOf(expanded));
    verify(scopeService, never()).getValidManualTargetsFromScopeAndLocalState(any(), any());
  }

  @Test
  void given_manualValuesResolvedToEndpoints_should_targetEachAssetOnce() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    Endpoint scoped = new Endpoint();
    scoped.setId("endpoint-scoped");
    Endpoint resolved = new Endpoint();
    resolved.setId("endpoint-resolved");
    doReturn(List.of(scoped)).when(scopeService).getValidAssets("workflow-1");
    doReturn(
            new ScopeService.ManualTargets(
                List.of(scoped, resolved),
                List.of("10.0.0.9"),
                Map.of("endpoint-resolved", List.of("10.0.0.5"))))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(new ConditionService.ExecutionBatch("{}", List.of(), null)),
            workflowRun,
            new Step());

    // Assert
    List<String> targets =
        expanded.stream()
            .map(batch -> JsonParser.parseString(batch.inputString()).getAsJsonObject())
            .map(json -> json.getAsJsonObject("_target"))
            .map(
                target ->
                    target.get("type").getAsString()
                        + "="
                        + (target.has("assetId")
                            ? target.get("assetId").getAsString()
                            : target.get("manual").getAsString()))
            .toList();
    assertEquals(
        List.of("ASSET=endpoint-scoped", "ASSET=endpoint-resolved", "MANUAL=10.0.0.9"), targets);
  }

  @Test
  void given_endpointStandingForRawValues_should_carryTheHashesOfThoseValues() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    Endpoint late = new Endpoint();
    late.setId("endpoint-late");
    doReturn(List.of()).when(scopeService).getValidAssets("workflow-1");
    doReturn(
            new ScopeService.ManualTargets(
                List.of(late), List.of(), Map.of("endpoint-late", List.of("10.0.0.9"))))
        .when(scopeService)
        .getValidManualTargetsFromScopeAndLocalState(eq("workflow-1"), any());

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(
            List.of(new ConditionService.ExecutionBatch("{}", List.of(), null)),
            workflowRun,
            new Step());

    // Assert
    assertEquals(1, expanded.size());
    assertEquals(":endpoint-late", expanded.getFirst().hash());
    assertEquals(Set.of(":10.0.0.9"), expanded.getFirst().aliasHashes());
  }

  @Test
  void given_discoveryStepOnItsManualSeed_should_runOnceWithoutExpansion() {
    // Arrange
    Workflow workflowRun = Workflow.builder().id("workflow-1").build();
    Step stepTemplate = new Step();
    stepTemplate.setData(
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-discovery",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"target_selector\\",\\"type\\":\\"select\\"},\
        {\\"key\\":\\"hostname\\",\\"type\\":\\"text\\"}]}"},
        "inject_content":{"target_selector":"manual","hostname":"filigran.io"}}
        """);
    List<ConditionService.ExecutionBatch> batches =
        List.of(new ConditionService.ExecutionBatch("{}", List.of(), null));

    // Act
    List<ConditionService.ExecutionBatch> expanded =
        injectExecutionStep.expandTargetBatches(batches, workflowRun, stepTemplate);

    // Assert
    assertSame(batches, expanded);
    verify(scopeService, never()).getValidAssets(any());
    verify(scopeService, never()).getValidManualTargetsFromScopeAndLocalState(any(), any());
  }

  @Test
  void given_emptyStepInput_should_keepOriginalContractContent() {
    // Arrange
    Step step = new Step();
    step.setId("step-2");
    step.setInput("{}");
    ObjectNode contentNode = mapper.createObjectNode();
    contentNode.put("target_ip", "0.0.0.0");

    // Act
    com.fasterxml.jackson.databind.node.ObjectNode updated =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "updateContentWithInputs", step, contentNode);

    // Assert
    assertNotNull(updated);
    assertEquals("0.0.0.0", updated.get("target_ip").asText());
    verify(conditionService, never()).findAllConditionsByStepId("step-2");
  }

  @Test
  void given_invalidStepInput_should_returnEmptyObject() {
    // Arrange
    Step step = new Step();
    step.setId("step-3");
    step.setInput("{invalid-json");
    ObjectNode contentNode = mapper.createObjectNode();
    contentNode.put("target_ip", "0.0.0.0");

    // Act
    com.fasterxml.jackson.databind.node.ObjectNode updated =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "updateContentWithInputs", step, contentNode);

    // Assert
    assertNotNull(updated);
    assertTrue(updated.isEmpty());
  }

  private InjectorContract contractWithDefault(String key, String defaultValue) {
    ObjectNode field = mapper.createObjectNode();
    field.put("key", key);
    field.put("cardinality", "1");
    field.putArray("defaultValue").add(defaultValue);
    ObjectNode convertedContent = mapper.createObjectNode();
    convertedContent.putArray("fields").add(field);
    InjectorContract contract = mock(InjectorContract.class);
    doReturn(convertedContent).when(contract).getConvertedContent();
    return contract;
  }

  private ObjectNode resolveContent(Inject inject, InjectorContract contract, Step step) {
    ObjectNode base =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveBaseInjectContent", inject, contract);
    return ReflectionTestUtils.invokeMethod(
        injectExecutionStep, "updateContentWithInputs", step, base);
  }

  /**
   * A ready step is saved in its workflow's tenant before it runs; the steps of these tests are
   * built in memory, so they take the tenant of the test's fixtures here.
   */
  private static Step inTestTenant(Step step) {
    step.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return step;
  }

  private Step stepWithPoolMapper(String stepId, String input) {
    Step step = new Step();
    step.setId(stepId);
    step.setInput(input);
    Condition mapperCondition = new Condition();
    mapperCondition.setType(ConditionType.MAPPER);
    mapperCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
    mapperCondition.setKey("target_ip");
    doReturn(List.of(mapperCondition)).when(conditionService).findAllConditionsByStepId(stepId);
    doReturn(true).when(conditionUtils).isMapperCondition(mapperCondition);
    return step;
  }

  @Test
  void given_noDefinedValueAndNoPoolValue_should_useContractDefault() {
    // Arrange
    InjectorContract contract = contractWithDefault("target_ip", "0.0.0.0");
    Step step = stepWithPoolMapper("step-default-1", "{}");

    // Act
    ObjectNode content = resolveContent(new Inject(), contract, step);

    // Assert
    assertEquals("0.0.0.0", content.get("target_ip").asText());
  }

  @Test
  void given_noDefinedValueButPoolValue_should_usePoolValueInsteadOfDefault() {
    // Arrange
    InjectorContract contract = contractWithDefault("target_ip", "0.0.0.0");
    Step step = stepWithPoolMapper("step-default-2", "{\"IPv4\":\"10.10.10.10\"}");

    // Act
    ObjectNode content = resolveContent(new Inject(), contract, step);

    // Assert
    assertEquals("10.10.10.10", content.get("target_ip").asText());
  }

  @Test
  void given_definedValueAndNoPoolValue_should_useDefinedValueInsteadOfDefault() {
    // Arrange
    InjectorContract contract = contractWithDefault("target_ip", "0.0.0.0");
    Inject inject = new Inject();
    ObjectNode injectContent = mapper.createObjectNode();
    injectContent.put("target_ip", "192.168.1.1");
    inject.setContent(injectContent);
    Step step = stepWithPoolMapper("step-default-3", "{}");

    // Act
    ObjectNode content = resolveContent(inject, contract, step);

    // Assert
    assertEquals("192.168.1.1", content.get("target_ip").asText());
  }

  @Test
  void given_blankDefinedValue_should_useContractDefault() {
    // Arrange
    InjectorContract contract = contractWithDefault("target_ip", "0.0.0.0");
    Inject inject = new Inject();
    ObjectNode injectContent = mapper.createObjectNode();
    injectContent.put("target_ip", "  ");
    inject.setContent(injectContent);
    Step step = stepWithPoolMapper("step-default-4", "{}");

    // Act
    ObjectNode content = resolveContent(inject, contract, step);

    // Assert
    assertEquals("0.0.0.0", content.get("target_ip").asText());
  }

  @Test
  void given_definedValueOnOtherField_should_keepDefaultOfUntouchedField() {
    // Arrange
    InjectorContract contract = contractWithDefault("target_ip", "0.0.0.0");
    Inject inject = new Inject();
    ObjectNode injectContent = mapper.createObjectNode();
    injectContent.put("other_field", "value");
    inject.setContent(injectContent);
    Step step = stepWithPoolMapper("step-default-5", "{}");

    // Act
    ObjectNode content = resolveContent(inject, contract, step);

    // Assert
    assertEquals("0.0.0.0", content.get("target_ip").asText());
    assertEquals("value", content.get("other_field").asText());
  }

  @Test
  void given_parsedContainsObjectArraysAndPrimitiveLists_should_extractValues() {
    // Arrange
    JsonObject parsed = new JsonObject();
    JsonArray portscan = new JsonArray();
    JsonObject portscanItem = new JsonObject();
    portscanItem.addProperty("asset_id", (String) null);
    portscanItem.addProperty("host", "0.0.0.0");
    portscanItem.addProperty("port", 135);
    portscanItem.addProperty("service", "TCP");
    JsonObject secondPortscanItem = new JsonObject();
    secondPortscanItem.addProperty("asset_id", (String) null);
    secondPortscanItem.addProperty("host", "127.0.0.1");
    secondPortscanItem.addProperty("port", 5432);
    secondPortscanItem.addProperty("service", "TCP");
    portscan.add(portscanItem);
    portscan.add(secondPortscanItem);
    parsed.add("portscan", portscan);

    JsonArray ips = new JsonArray();
    ips.add(new JsonPrimitive("0.0.0.0"));
    ips.add(new JsonPrimitive("127.0.0.1"));
    parsed.add("ips", ips);

    JsonArray ports = new JsonArray();
    ports.add(new JsonPrimitive(135));
    ports.add(new JsonPrimitive(5432));
    parsed.add("ports", ports);

    Map<String, JsonElement> outputEntry = new HashMap<>();
    outputEntry.put("parsed", parsed);

    // Act
    JsonObject extracted =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "extractDataFromParsed", List.of(outputEntry));

    // Assert
    assertNotNull(extracted);
    assertTrue(extracted.get("portscan").isJsonArray());
    assertEquals(2, extracted.getAsJsonArray("portscan").size());
    assertEquals(portscanItem, extracted.getAsJsonArray("portscan").get(0).getAsJsonObject());
    assertEquals(secondPortscanItem, extracted.getAsJsonArray("portscan").get(1).getAsJsonObject());
    assertEquals("0.0.0.0", extracted.getAsJsonArray("ips").get(0).getAsString());
    assertEquals("127.0.0.1", extracted.getAsJsonArray("ips").get(1).getAsString());
    assertEquals(135, extracted.getAsJsonArray("ports").get(0).getAsInt());
    assertEquals(5432, extracted.getAsJsonArray("ports").get(1).getAsInt());
  }

  @Test
  void given_parsedContainsSingleObject_should_wrapValueIntoArray() {
    // Arrange
    JsonObject parsed = new JsonObject();
    JsonObject credential = new JsonObject();
    credential.addProperty("username", "admin");
    credential.addProperty("password", "secret");
    parsed.add("credentials", credential);

    Map<String, JsonElement> outputEntry = new HashMap<>();
    outputEntry.put("parsed", parsed);

    // Act
    JsonObject extracted =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "extractDataFromParsed", List.of(outputEntry));

    // Assert
    assertNotNull(extracted);
    assertTrue(extracted.get("credentials").isJsonArray());
    assertEquals(1, extracted.getAsJsonArray("credentials").size());
    assertEquals(credential, extracted.getAsJsonArray("credentials").get(0).getAsJsonObject());
  }

  @Test
  void given_payloadOutputMarkedAsNonFinding_should_stillBuildTypeMapping() {
    // Arrange
    ContractOutputElement outputElement = new ContractOutputElement();
    outputElement.setKey("output");
    outputElement.setType(ContractOutputType.ActionOutput);
    outputElement.setName("output");
    outputElement.setRule(".*");
    outputElement.setFinding(false);
    OutputParser outputParser = new OutputParser();
    outputParser.setMode(ParserMode.STDOUT);
    outputParser.setType(ParserType.REGEX);
    outputParser.addContractOutputElement(outputElement);

    Payload payload = new Payload();
    payload.addOutputParser(outputParser);

    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setPayload(payload);

    Inject inject = new Inject();
    inject.setInjectorContract(injectorContract);

    // Act
    @SuppressWarnings("unchecked")
    Map<String, ChainingMappedType> typeMappings =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "buildTypeMappingsFromInject", inject);

    // Assert
    assertNotNull(typeMappings);
    assertTrue(typeMappings.containsKey("output"));
    ChainingMappedType mappedType = typeMappings.get("output");
    assertNotNull(mappedType);
    assertEquals(ChainingTypeKind.PRIMITIVE, mappedType.kind());
    assertEquals(List.of(PrimitiveType.ActionOutput), mappedType.primitiveTypes());
  }

  @Test
  void create_shouldThrowException_whenStepDataIsNull() {
    StepsCreateInput.StepInput stepInput = new StepsCreateInput.StepInput();
    Workflow workflow = new Workflow();
    workflow.setSimulation(ExerciseFixture.createDefaultExercise());

    IllegalArgumentException ex =
        Assertions.assertThrows(
            IllegalArgumentException.class, () -> injectExecutionStep.create(stepInput, workflow));

    Assertions.assertEquals("Data step of new step (TEMPLATE) is null", ex.getMessage());
  }

  @Test
  void run_shouldReturnNull_whenJsonIsInvalid() {
    Step step = new Step();
    step.setData("{ invalid json }");

    ChainingException ex =
        Assertions.assertThrows(
            ChainingException.class, () -> injectExecutionStep.run(inTestTenant(step)));
    Assertions.assertEquals("Step (READY) : Error processing JSON to Inject ", ex.getMessage());
  }

  @Test
  void run_shouldReturnNull_whenInjectHasNoInjectorContract() {
    // PREPARE
    Step step = new Step();
    step.setId("step-ID");
    step.setData("{}");
    // ACT
    ChainingException ex =
        Assertions.assertThrows(
            ChainingException.class, () -> injectExecutionStep.run(inTestTenant(step)));
    // ASSERT
    Assertions.assertEquals(
        "Injector contract not found for step (READY) ID: step-ID", ex.getMessage());
  }

  @Test
  @DisplayName("given a ready step with no tenant should refuse the run naming the step")
  void given_readyStepWithNoTenant_should_refuseTheRunNamingTheStep() {
    // ARRANGE: a step that names no tenant, so its inject has no tenant to be read in
    Step step = new Step();
    step.setId("step-with-no-tenant");
    step.setData("{}");

    // ACT
    ChainingException ex =
        Assertions.assertThrows(ChainingException.class, () -> injectExecutionStep.run(step));

    // ASSERT: a ChainingException, which StepEventService#run answers by ending the step
    Assertions.assertEquals(
        "Step (READY) ID: step-with-no-tenant names no tenant", ex.getMessage());
  }

  /**
   * Tests the creation of a step (InjectExecutionAction) from an InjectInput.
   *
   * <p>This test verifies that:
   *
   * <ul>
   *   <li>An {@link InjectInput} JSON payload is correctly deserialized
   *   <li>An Inject step is generated using {@link
   *       InjectExecutionStep#getInjectAsStepsCreateInput(InjectInput)}
   *   <li>A MAPPER condition is correctly transformed into step input mapping
   *   <li>The step template is created with the expected action and status
   *   <li>The step data contains a valid serialized inject with its injector contract
   *   <li>The step input correctly references the source step, path, and key
   * </ul>
   *
   * <p>This ensures that an Inject can be converted into a workflow step template with proper input
   * mapping and metadata.
   */
  @Test
  public void createTest() throws JsonProcessingException, ChainingException {
    // PREPARE
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    // ASSERT
    assertEquals(StepActionClass.INJECT_EXECUTION, stepTemplate.getStepAction());
    assertEquals(StepStatus.TEMPLATE, stepTemplate.getStatus());
    assertFalse(stepTemplate.getData().isEmpty());
    assertFalse(stepTemplate.getData().isBlank());
    assertEquals(
        injectorContractSaved.getId(),
        StepService.getField(
            stepTemplate.getData(), "inject_injector_contract.injector_contract_id"));
    assertEquals("output.message.ip", StepService.getField(stepTemplate.getInput(), "input.path"));
    assertEquals("[\"IPv4\"]", StepService.getField(stepTemplate.getInput(), "input.keyTypes"));
  }

  /**
   * Seeds an injector and an injector contract linked to it in {@code tenant}, written in that
   * tenant's scope and flushed before the caller sets its own scope, so no statement writes them
   * from the scope of the test's own tenant.
   */
  private InjectorContract seedLinkedInjectorAndContractIn(Tenant tenant)
      throws JsonProcessingException {
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenant.getId()));
    Injector injectorToSave = InjectorFixture.createDefaultPayloadInjector();
    injectorToSave.setTenantId(tenant.getId());
    Injector injector = injectorRepository.save(injectorToSave);
    InjectorContract contract = InjectorContractFixture.createImplantInjectorContract();
    contract.setTenant(tenant);
    contract.addInjector(injector);
    InjectorContract contractSaved = injectorContractRepository.save(contract);
    injector.linkContract(contractSaved);
    injectorRepository.save(injector);
    entityManager.flush();
    return contractSaved;
  }

  /**
   * Pins the tenant {@code InjectExecutionStep#create} passes for the contract: the simulation's
   * own tenant, not the default tenant. The contract service is a mock that answers only for the
   * exact (contract id, simulation tenant id) pair, and the contract row exists only under the
   * simulation's tenant. Two checks fail when the computation takes the default tenant: the stub
   * does not match (the mocked service returns {@code null}, failing {@code
   * injectUtils.resolveInjector}) and the existence check, a repository query with an explicit
   * tenant id predicate, finds no row for the default tenant.
   *
   * <p>This class arms the {@code documents} table only, so {@code injectors_contracts} is not
   * isolated here: the test proves which tenant id the step passes on, and the explicit predicate
   * of the existence check. It does not prove the statement inspector scopes the contract read.
   */
  @Test
  public void given_simulationInAnotherTenant_should_resolveInjectorContractInSimulationsTenant()
      throws Exception {
    // PREPARE: a second tenant holding its own copy of the injector contract, under its own id. A
    // bare tenant row is enough (no provisioning side effects, no mock user to attach), mirroring
    // the foreign-tenant document test above.
    Tenant otherTenant =
        tenantRepository.save(
            TenantFixture.getTenant("inject-execution-step-other-" + UUID.randomUUID()));
    entityManager.flush();
    String currentTenantId = Tenant.DEFAULT_TENANT_UUID;
    InjectorContract otherContractSaved = seedLinkedInjectorAndContractIn(otherTenant);
    // The caller belongs to both tenants and names neither, so the request scope holds both.
    tenantTx.setScopeOnCurrentTransaction(
        TxCtx.forTenants(List.of(currentTenantId, otherTenant.getId())));

    doReturn(otherContractSaved)
        .when(injectorContractService)
        .injectorContractInTenant(eq(otherContractSaved.getId()), eq(otherTenant.getId()));

    // No explicit injector id: resolveInjector's bare-id branch resolves in the test's own tenant,
    // not otherTenant, and is not the computation under test here.
    // Leaving the id blank exercises its other branch instead: auto-resolving from the contract's
    // own linked injectors, the injector the seed linked to otherContractSaved.
    String otherInjectInputJson =
        injectInputJson
            .replace(injectorContractSaved.getId(), otherContractSaved.getId())
            .replace(
                "\"inject_injector\": \""
                    + injectorContractSaved.getInjectors().stream()
                        .findFirst()
                        .orElseThrow()
                        .getId()
                    + "\"",
                "\"inject_injector\": \"\"");
    InjectInput injectInput = mapper.readValue(otherInjectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    Exercise simulationInOtherTenant = ExerciseFixture.createDefaultExercise();
    simulationInOtherTenant.setTenant(otherTenant);
    workflowTemplate.setSimulation(simulationInOtherTenant);

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);

    // ASSERT: the resolved contract is the simulation tenant's own copy.
    assertTrue(stepTemplateOpt.isPresent());
    assertEquals(
        otherContractSaved.getId(),
        StepService.getField(
            stepTemplateOpt.get().getData(), "inject_injector_contract.injector_contract_id"));
    verify(injectorContractService)
        .injectorContractInTenant(eq(otherContractSaved.getId()), eq(otherTenant.getId()));
  }

  /**
   * Pins the tenant {@link InjectExecutionStep#stepData} resolves a step's documents in: the parent
   * simulation's own tenant, not the default tenant (#7961). A document id that only exists under
   * another tenant must be refused exactly like an unknown id, the same contract {@code
   * DocumentService#documentInTenant} already applies to a simulation inject's own create/update
   * path (see {@code InjectDocumentLinkTenantTest}).
   */
  @Test
  public void given_stepDocumentInAnotherTenant_should_refuseTheCreate() throws Exception {
    // PREPARE: a document that exists, but only under another tenant.
    Tenant otherTenant =
        tenantRepository.save(
            TenantFixture.getTenant("inject-execution-step-doc-" + UUID.randomUUID()));
    Document documentInOtherTenant = DocumentFixture.getDocumentJpeg();
    documentInOtherTenant.setTenant(otherTenant);
    documentInOtherTenant = documentRepository.save(documentInOtherTenant);
    entityManager.flush();

    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    InjectDocumentInput documentInput = new InjectDocumentInput();
    documentInput.setDocumentId(documentInOtherTenant.getId());
    injectInput.setDocuments(List.of(documentInput));
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // ACT & ASSERT: the simulation's own tenant (the default tenant here) has no such document.
    assertThrows(
        ElementNotFoundException.class, () -> injectExecutionStep.create(step, workflowTemplate));
  }

  /**
   * The same-tenant counterpart of the test above: a document of the simulation's own tenant still
   * links normally.
   */
  @Test
  public void given_stepDocumentInTheSimulationsTenant_should_linkIt() throws Exception {
    // PREPARE: a document that exists in the simulation's own tenant (the default tenant here).
    Document ownDocument = DocumentFixture.getDocumentJpeg();
    ownDocument.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    ownDocument = documentRepository.save(ownDocument);
    entityManager.flush();

    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    InjectDocumentInput documentInput = new InjectDocumentInput();
    documentInput.setDocumentId(ownDocument.getId());
    injectInput.setDocuments(List.of(documentInput));
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);

    // ASSERT
    assertTrue(stepTemplateOpt.isPresent());
    JsonNode data = mapper.readTree(stepTemplateOpt.get().getData());
    assertEquals(
        ownDocument.getId(), data.withArray("inject_documents").get(0).get("document_id").asText());
  }

  /**
   * Tests the transition of a step (InjectExecutionAction) from TEMPLATE to READY (ready state).
   *
   * <p>This test verifies that:
   *
   * <ul>
   *   <li>A step template (InjectExecutionAction) can be converted into a READY step
   *   <li>The input provided at runtime is correctly set on the READY step
   *   <li>The step is properly associated with a workflow in RUN state
   * </ul>
   *
   * <p>This ensures that a step (InjectExecutionAction) is correctly prepared for execution with
   * runtime-specific input.
   */
  @Test
  public void readyTest() throws JsonProcessingException, ChainingException {
    // PREPARE
    mapper.readValue(injectInputJson, InjectInput.class);
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);

    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();
    // ASSERT
    assertEquals("do defined", StepService.getField(stepReady.getInput(), "input"));
  }

  /**
   * Tests the execution of a step (InjectExecutionAction).
   *
   * <p>This test verifies that:
   *
   * <ul>
   *   <li>A READY step can be executed
   *   <li>The inject is created and executed during the RUN phase
   *   <li>The inject identifier is correctly injected back into the step data
   * </ul>
   *
   * <p>This ensures that the execution phase of an Inject Execution step properly updates the step
   * state with runtime execution information.
   */
  @Test
  public void runTest() throws JsonProcessingException, ChainingException {
    // PREPARE
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    mapper.readValue(injectInputJson, InjectInput.class);
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));
    // ACT

    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady1 = stepReadyOpt.get();
    Optional<Step> stepReadyOpt2 = injectExecutionStep.run(inTestTenant(stepReady1));
    assertTrue(stepReadyOpt2.isPresent());
    Step stepReady = stepReadyOpt2.get();

    // ASSERT
    assertNotNull(StepService.getField(stepReady.getData(), "inject_id"));
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    Inject createdInject = injectRepository.findById(injectId).orElseThrow();
    assertEquals(2, createdInject.getContent().withArray("expectations").size());
  }

  @Test
  public void run_shouldSetPredefinedExpectations_whenStepHasNoExpectationsInData()
      throws JsonProcessingException, ChainingException {
    // PREPARE
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    JsonNode injectorContractContent = mapper.readTree(injectorContractSaved.getContent());
    int expectedPredefinedExpectations = 0;
    for (JsonNode field : injectorContractContent.path("fields")) {
      if ("expectations".equals(field.path("key").asText())) {
        JsonNode available = field.path(AVAILABLE_EXPECTATIONS);
        for (JsonNode exp : available) {
          if (exp.path(IS_PREDEFINED_EXPECTATION).asBoolean(false)) {
            expectedPredefinedExpectations++;
          }
        }
        break;
      }
    }

    ObjectNode injectInputNode = (ObjectNode) mapper.readTree(injectInputJson);
    ((ObjectNode) injectInputNode.get("inject_content")).remove("expectations");
    InjectInput injectInput = mapper.treeToValue(injectInputNode, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    Optional<Step> stepRunOpt = injectExecutionStep.run(inTestTenant(stepReady));
    assertTrue(stepRunOpt.isPresent());

    // ASSERT
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    Inject createdInject = injectRepository.findById(injectId).orElseThrow();
    assertEquals(
        expectedPredefinedExpectations,
        createdInject.getContent().withArray("expectations").size());
  }

  @Test
  public void run_shouldKeepStepExpectations_whenCustomExpectationProvidedInStepData()
      throws JsonProcessingException, ChainingException {
    // PREPARE
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    ObjectNode injectInputNode = (ObjectNode) mapper.readTree(injectInputJson);
    ObjectNode injectContentNode = (ObjectNode) injectInputNode.get("inject_content");
    ObjectNode customExpectationNode = mapper.createObjectNode();
    customExpectationNode.put("expectation_type", "DETECTION");
    customExpectationNode.put("expectation_name", "Custom detection expectation");
    customExpectationNode.putNull("expectation_description");
    customExpectationNode.put("expectation_score", 80);
    customExpectationNode.put("expectation_expectation_group", false);
    customExpectationNode.put("expectation_expiration_time", 3600);
    injectContentNode.set("expectations", mapper.createArrayNode().add(customExpectationNode));

    InjectInput injectInput = mapper.treeToValue(injectInputNode, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    Optional<Step> stepRunOpt = injectExecutionStep.run(inTestTenant(stepReady));
    assertTrue(stepRunOpt.isPresent());

    // ASSERT
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    Inject createdInject = injectRepository.findById(injectId).orElseThrow();
    assertEquals(1, createdInject.getContent().withArray("expectations").size());
    assertEquals(
        "Custom detection expectation",
        createdInject
            .getContent()
            .withArray("expectations")
            .get(0)
            .path("expectation_name")
            .asText());
  }

  @Test
  public void run_shouldKeepNoExpectations_whenStepDataHasEmptyExpectations()
      throws JsonProcessingException, ChainingException {
    // PREPARE
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    ObjectNode injectInputNode = (ObjectNode) mapper.readTree(injectInputJson);
    ((ObjectNode) injectInputNode.get("inject_content"))
        .set("expectations", mapper.createArrayNode());
    InjectInput injectInput = mapper.treeToValue(injectInputNode, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    Optional<Step> stepRunOpt = injectExecutionStep.run(inTestTenant(stepReady));
    assertTrue(stepRunOpt.isPresent());

    // ASSERT
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    Inject createdInject = injectRepository.findById(injectId).orElseThrow();
    assertTrue(createdInject.getContent().withArray("expectations").isEmpty());
  }

  @Test
  public void run_shouldReturnNull_whenInjectorIsNotFoundInDatabase()
      throws JsonProcessingException, ChainingException {
    // PREPARE

    // New StepsCreateInput & ConditionCreateInput
    mapper.readValue(injectInputJson, InjectInput.class);
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));
    // ACT CREATE + READY + RUN

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    // PERSIST STEP TEMPLATE
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    // SIMUL LAUNCH WORKFLOW
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    String injectorIdsJson =
        StepService.getField(
            stepReady.getData(), "inject_injector_contract.injector_contract_injectors");
    assertNotNull(injectorIdsJson);
    String[] injectorIds = mapper.readValue(injectorIdsJson, String[].class);
    for (String id : injectorIds) {
      injectorRepository.deleteByInjectorId(id);
    }
    entityManager.flush();
    entityManager.clear();

    // Clear injectors from the mocked contract so the code cannot resolve them
    injectorContractSaved.clearInjectors();

    // ACT
    ChainingException ex =
        Assertions.assertThrows(
            ChainingException.class, () -> injectExecutionStep.run(inTestTenant(stepReady)));
    // ASSERT
    Assertions.assertEquals(
        "Injector not found for injectorId "
            + injectorIds[0]
            + " and step (READY) ID "
            + stepReady.getId(),
        ex.getMessage());
  }

  @Test
  public void shouldFailInjectStatusAndReturnNull_whenExecutorThrowsException() throws Exception {
    // PREPARE
    RuntimeException exception = new RuntimeException("direct execute throw an exception");

    doThrow(exception).when(executor).directExecute(any());

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    mapper.readValue(injectInputJson, InjectInput.class);
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    workflowRun.setSimulation(workflowTemplate.getSimulation());

    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    ChainingException ex =
        Assertions.assertThrows(
            ChainingException.class, () -> injectExecutionStep.run(inTestTenant(stepReady)));

    // ASSERT

    verify(executor).directExecute(any());

    // ASSERT
    Assertions.assertTrue(ex.getMessage().contains("Inject execution failed. Inject ID: "));
    String idInject = ex.getMessage().replace("Inject execution failed. Inject ID: ", "");
    Assertions.assertFalse(
        injectRepository.findById(idInject).isPresent(), idInject + " should not be persisted");
  }

  @Test
  void given_noAssetExecuted_should_failInjectAndEndStepWithoutRollback() throws Exception {
    // Arrange
    doThrow(new ExecutionExecutorException("No asset executed"))
        .when(executor)
        .directExecute(any());
    Step stepReady = createReadyStepForRun();

    // Act
    Optional<Step> stepRunOpt = injectExecutionStep.run(inTestTenant(stepReady));

    // Assert
    assertTrue(stepRunOpt.isEmpty(), "the step must be ended, not moved to RUN");
    Boolean rollbackOnly =
        new TransactionTemplate(transactionManager).execute(TransactionStatus::isRollbackOnly);
    assertFalse(rollbackOnly, "the transaction must still be able to commit");
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    InjectStatus injectStatus =
        injectRepository.findById(injectId).orElseThrow().getStatus().orElseThrow();
    assertEquals(ExecutionStatus.ERROR, injectStatus.getName());
    assertTrue(
        injectStatus.getTraces().stream()
            .anyMatch(
                trace ->
                    ExecutionTraceStatus.ERROR.equals(trace.getStatus())
                        && "No asset executed".equals(trace.getMessage())),
        "the failure reason must be kept as an error trace");
  }

  @Test
  void given_stoppedConnectorInstance_should_failInjectAndEndStepWithoutRollback()
      throws Exception {
    // Arrange: a final failure other than "no agent", here the injector's connector is stopped
    String reason = "No started connector instance found for injector type: openaev_nmap";
    doThrow(new UnexecutableInjectException(reason)).when(executor).directExecute(any());
    Step stepReady = createReadyStepForRun();

    // Act
    Optional<Step> stepRunOpt = injectExecutionStep.run(inTestTenant(stepReady));

    // Assert
    assertTrue(stepRunOpt.isEmpty(), "the step must be ended, not moved to RUN");
    Boolean rollbackOnly =
        new TransactionTemplate(transactionManager).execute(TransactionStatus::isRollbackOnly);
    assertFalse(rollbackOnly, "the transaction must still be able to commit");
    String injectId = StepService.getField(stepReady.getData(), "inject_id");
    InjectStatus injectStatus =
        injectRepository.findById(injectId).orElseThrow().getStatus().orElseThrow();
    assertEquals(ExecutionStatus.ERROR, injectStatus.getName());
    assertTrue(
        injectStatus.getTraces().stream()
            .anyMatch(
                trace ->
                    ExecutionTraceStatus.ERROR.equals(trace.getStatus())
                        && reason.equals(trace.getMessage())),
        "the failure reason must be kept as an error trace");
  }

  @Test
  void given_noAssetExecutedOnRollbackOnlyTransaction_should_throwChainingException()
      throws Exception {
    // Arrange: an inner transactional call already doomed the transaction before the executor
    // gave up, so the failure cannot be recorded and the rollback must be kept
    doAnswer(
            invocation -> {
              TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
              throw new ExecutionExecutorException("No asset executed");
            })
        .when(executor)
        .directExecute(any());
    Step stepReady = createReadyStepForRun();

    // Act
    ChainingException ex =
        assertThrows(
            ChainingException.class, () -> injectExecutionStep.run(inTestTenant(stepReady)));

    // Assert
    assertTrue(ex.getMessage().startsWith("Inject execution failed. Inject ID: "));
    assertInstanceOf(ExecutionExecutorException.class, ex.getCause());
  }

  private Step createReadyStepForRun() throws JsonProcessingException, ChainingException {
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Step stepTemplate = injectExecutionStep.create(step, workflowTemplate).orElseThrow();
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    workflowRun.setSimulation(workflowTemplate.getSimulation());
    return injectExecutionStep
        .ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun)
        .orElseThrow();
  }

  // ---------------------------------------------------------------------------
  // resolveAudienceRecipients (tabletop audience: teams, scope players, denylist)
  // ---------------------------------------------------------------------------

  /** A tabletop (email) step snapshot with teams explicitly picked in the drawer. */
  private static final String AUDIENCE_STEP_WITH_EXPLICIT_TEAMS_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-email",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"}]}"},
      "inject_all_teams":false,"inject_teams":["team-1"]}
      """;

  /** The same tabletop step snapshot with no audience configured in the drawer. */
  private static final String AUDIENCE_STEP_WITHOUT_AUDIENCE_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-email",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"}]}"},
      "inject_all_teams":false,"inject_teams":[]}
      """;

  private Step audienceReadyStep(String data) {
    Step readyStep = new Step();
    readyStep.setWorkflow(Workflow.builder().id("workflow-1").build());
    readyStep.setData(data);
    return readyStep;
  }

  @Test
  void given_audienceStepWithDeniedTeamMember_whenResolvingRecipients_thenDeniedPlayerIsExcluded() {
    // Arrange
    User keptUser = new User();
    keptUser.setId("user-kept");
    User deniedUser = new User();
    deniedUser.setId("user-denied");
    Team team = new Team();
    team.setId("team-1");
    team.setName("Blue team");
    team.setUsers(List.of(keptUser, deniedUser));

    Exercise exercise = ExerciseFixture.createDefaultExercise();
    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    inject.setExercise(exercise);
    inject.setTeams(new ArrayList<>(List.of(team)));

    Step readyStep = audienceReadyStep(AUDIENCE_STEP_WITH_EXPLICIT_TEAMS_DATA);

    doReturn(Set.of("user-denied")).when(scopeService).getDeniedPlayerIds("workflow-1");
    doAnswer(invocation -> mock(ExecutionContext.class))
        .when(executionContextService)
        .executionContext(any(User.class), any(Inject.class), anyString());

    // Act
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert
    assertNotNull(recipients);
    assertEquals(1, recipients.size());
    verify(executionContextService).executionContext(keptUser, inject, "Blue team");
    verify(executionContextService, never())
        .executionContext(eq(deniedUser), any(Inject.class), anyString());
    // Explicit drawer audience stays authoritative: scope players are never consulted.
    verify(scopeService, never()).getValidPlayers(any());
    // The denylist travels into the enable step so the denied player is never persisted into
    // the simulation audience (exercise_teams_users) either.
    verify(exerciseTeamUserService)
        .enableTargetedTeamMembers(exercise.getId(), List.of("team-1"), Set.of("user-denied"));
  }

  @Test
  void
      given_audienceStepWithTeamMemberOutsideTenant_whenResolvingRecipients_thenOutsiderIsExcluded() {
    // Arrange
    User member = new User();
    member.setId("user-member");
    User outsider = new User();
    outsider.setId("user-outsider");
    Team team = new Team();
    team.setId("team-1");
    team.setName("Blue team");
    team.setUsers(List.of(member, outsider));

    Exercise exercise = ExerciseFixture.createDefaultExercise();
    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    inject.setExercise(exercise);
    inject.setTeams(new ArrayList<>(List.of(team)));

    Step readyStep = audienceReadyStep(AUDIENCE_STEP_WITH_EXPLICIT_TEAMS_DATA);

    doReturn(Set.of()).when(scopeService).getDeniedPlayerIds("workflow-1");
    doReturn(List.of(member))
        .when(tenantUserService)
        .findMembers(eq(Tenant.DEFAULT_TENANT_UUID), anyList());
    doAnswer(invocation -> mock(ExecutionContext.class))
        .when(executionContextService)
        .executionContext(any(User.class), any(Inject.class), anyString());

    // Act
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert
    assertNotNull(recipients);
    assertEquals(1, recipients.size());
    verify(executionContextService).executionContext(member, inject, "Blue team");
    verify(executionContextService, never())
        .executionContext(eq(outsider), any(Inject.class), anyString());
    // The denylist stays the scope's own: enabling filters the tenant members by itself
    verify(exerciseTeamUserService)
        .enableTargetedTeamMembers(exercise.getId(), List.of("team-1"), Set.of());
  }

  private static List<User> usersOfIds(List<String> ids) {
    return ids.stream()
        .map(
            id -> {
              User user = new User();
              user.setId(id);
              return user;
            })
        .toList();
  }

  @Test
  void
      given_audienceStepWithoutAudience_whenResolvingRecipients_thenScopePlayersAreDirectRecipients() {
    // Arrange
    User scopePlayer = new User();
    scopePlayer.setId("player-1");

    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    inject.setExercise(ExerciseFixture.createDefaultExercise());

    Step readyStep = audienceReadyStep(AUDIENCE_STEP_WITHOUT_AUDIENCE_DATA);

    doReturn(List.of(scopePlayer)).when(scopeService).getValidPlayers("workflow-1");
    doReturn(Set.of()).when(scopeService).getDeniedPlayerIds("workflow-1");
    doAnswer(invocation -> mock(ExecutionContext.class))
        .when(executionContextService)
        .executionContext(any(User.class), any(Inject.class), anyString());

    // Act
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert
    assertNotNull(recipients);
    assertEquals(1, recipients.size());
    verify(executionContextService).executionContext(scopePlayer, inject, "Direct execution");
    // No targeted team to enable on the simulation.
    verifyNoInteractions(exerciseTeamUserService);
  }

  @Test
  void given_audienceStepWithRecipientsMapper_whenResolvingRecipients_thenScopePlayersAreSkipped() {
    // Arrange: a mapper feeds the "recipients" content field from upstream outputs, so the
    // mapped audience is authoritative and scope players must not widen it.
    Inject inject = new Inject();
    inject.setExercise(ExerciseFixture.createDefaultExercise());

    Step readyStep = audienceReadyStep(AUDIENCE_STEP_WITHOUT_AUDIENCE_DATA);
    readyStep.setId("ready-mapper-1");

    Condition recipientsMapper = new Condition();
    recipientsMapper.setType(ConditionType.MAPPER);
    recipientsMapper.setKey("recipients");
    doReturn(Map.of("ready-mapper-1", List.of(recipientsMapper)))
        .when(conditionService)
        .findAllConditionsByStepIds(any());

    // Act
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert
    assertNotNull(recipients);
    assertTrue(recipients.isEmpty());
    verify(scopeService, never()).getValidPlayers(any());
  }

  @Test
  void
      given_playerBothInTargetedTeamAndScope_whenResolvingRecipients_thenSingleRecipientWithTeamLabel() {
    // Arrange
    User player = new User();
    player.setId("player-1");
    Team team = new Team();
    team.setId("team-1");
    team.setName("Blue team");
    team.setUsers(List.of(player));

    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    inject.setExercise(ExerciseFixture.createDefaultExercise());
    // Teams set by the scope audience fallback; the drawer itself holds no audience.
    inject.setTeams(new ArrayList<>(List.of(team)));

    Step readyStep = audienceReadyStep(AUDIENCE_STEP_WITHOUT_AUDIENCE_DATA);

    doReturn(List.of(player)).when(scopeService).getValidPlayers("workflow-1");
    doReturn(Set.of()).when(scopeService).getDeniedPlayerIds("workflow-1");
    doAnswer(invocation -> mock(ExecutionContext.class))
        .when(executionContextService)
        .executionContext(any(User.class), any(Inject.class), anyString());

    // Act
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert
    assertNotNull(recipients);
    assertEquals(1, recipients.size());
    verify(executionContextService).executionContext(player, inject, "Blue team");
    verify(executionContextService, never()).executionContext(player, inject, "Direct execution");
  }

  // ---------------------------------------------------------------------------
  // getInjectFromDataStep audience fallback (scope teams consumed at run time)
  // ---------------------------------------------------------------------------

  /** Email-style (audience-centric) contract content: team + recipients fields, no payload. */
  private static final String EMAIL_CONTRACT_CONTENT =
      "{\"fields\":[{\"key\":\"teams\",\"type\":\"team\",\"cardinality\":\"n\"},"
          + "{\"key\":\"recipients\",\"type\":\"text\",\"cardinality\":\"1\"},"
          + "{\"key\":\"subject\",\"type\":\"text\",\"cardinality\":\"1\"}]}";

  /**
   * Builds a READY email step through the real create/ready path so its data carries the full
   * serialized inject and contract snapshot, with the given teams picked in the drawer.
   */
  private Step emailReadyStep(List<String> drawerTeamIds) throws Exception {
    return emailReadyStep(drawerTeamIds, List.of());
  }

  /**
   * Same as {@link #emailReadyStep(List)} with attachment documents picked in the drawer, so the
   * step data carries {@code inject_documents} link objects serialized from the inject entity.
   */
  private Step emailReadyStep(List<String> drawerTeamIds, List<Document> drawerDocuments)
      throws Exception {
    return emailReadyStep(drawerTeamIds, drawerDocuments, false);
  }

  /** Same as {@link #emailReadyStep(List)} with all-teams mode selected in the drawer. */
  private Step emailReadyStepInAllTeamsMode() throws Exception {
    return emailReadyStep(List.of(), List.of(), true);
  }

  private Step emailReadyStep(
      List<String> drawerTeamIds, List<Document> drawerDocuments, boolean allTeams)
      throws Exception {
    Injector emailInjector =
        injectorRepository.save(
            InjectorFixture.createInjector(
                UUID.randomUUID().toString(), "Email injector", "openaev_email_test"));
    InjectorContract emailContract =
        InjectorContractFixture.createInjectorContract(
            Map.of("en", "Email"), EMAIL_CONTRACT_CONTENT);
    emailContract.addInjector(emailInjector);
    InjectorContract emailContractSaved = injectorContractRepository.save(emailContract);
    emailInjector.linkContract(emailContractSaved);
    injectorRepository.save(emailInjector);
    doReturn(emailContractSaved)
        .when(injectorContractService)
        .injectorContractInTenant(
            eq(emailContractSaved.getId()), eq(emailContractSaved.getTenant().getId()));

    String teamsJson =
        drawerTeamIds.stream()
            .map(id -> "\"" + id + "\"")
            .collect(java.util.stream.Collectors.joining(","));
    String documentsJson =
        drawerDocuments.stream()
            .map(d -> "{\"document_id\":\"" + d.getId() + "\",\"document_attached\":true}")
            .collect(java.util.stream.Collectors.joining(","));
    String emailInputJson =
        """
        {"type":"inject","inject_title":"tabletop email","inject_description":"",
         "inject_injector_contract":"%s","inject_injector":"%s",
         "inject_content":{"subject":"Subject","body":"Body"},
         "inject_depends_on":[],"inject_depends_duration":0,
         "inject_teams":[%s],"inject_assets":[],"inject_asset_groups":[],
         "inject_documents":[%s],"inject_all_teams":%s,"inject_tags":[],"inject_enabled":true}
        """
            .formatted(
                emailContractSaved.getId(),
                emailInjector.getId(),
                teamsJson,
                documentsJson,
                allTeams);
    InjectInput injectInput = mapper.readValue(emailInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    Step stepTemplate = injectExecutionStep.create(step, workflowTemplate).orElseThrow();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    return injectExecutionStep.ready(stepTemplate, null, workflowRun).orElseThrow();
  }

  @Test
  void given_audienceStepWithoutDrawerAudience_whenBuildingInject_thenScopeTeamsAreConsumed()
      throws Exception {
    // Arrange
    Step readyStep = emailReadyStep(List.of());
    Team scopeTeam = new Team();
    scopeTeam.setId("scope-team-1");
    scopeTeam.setName("Scope team");
    doReturn(List.of(scopeTeam)).when(scopeService).getValidTeams(any());

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: empty drawer audience falls back to the workflow scope's teams.
    assertNotNull(inject);
    assertEquals(List.of("scope-team-1"), inject.getTeams().stream().map(Team::getId).toList());
  }

  @Test
  void given_audienceStepWithRecipientsMapper_whenBuildingInject_thenScopeFallbackIsSkipped()
      throws Exception {
    // Arrange: the step's audience is mapper-fed (upstream findings mapped into "recipients"),
    // so the scope-team fallback must not widen the mapped audience.
    Step readyStep = emailReadyStep(List.of());
    readyStep.setId("ready-step-mapper");
    Condition recipientsMapper = new Condition();
    recipientsMapper.setType(ConditionType.MAPPER);
    recipientsMapper.setKey("recipients");
    doReturn(Map.of("ready-step-mapper", List.of(recipientsMapper)))
        .when(conditionService)
        .findAllConditionsByStepIds(any());

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert
    assertNotNull(inject);
    assertTrue(inject.getTeams() == null || inject.getTeams().isEmpty());
    verify(scopeService, never()).getValidTeams(any());
  }

  @Test
  void given_audienceStepWithExplicitDrawerTeams_whenBuildingInject_thenScopeIsNotConsulted()
      throws Exception {
    // Arrange
    Team drawerTeam = teamRepository.save(TeamFixture.getDefaultTeam());
    Step readyStep = emailReadyStep(List.of(drawerTeam.getId()));

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: the drawer audience stays authoritative, the scope is never consulted.
    assertNotNull(inject);
    assertEquals(List.of(drawerTeam.getId()), inject.getTeams().stream().map(Team::getId).toList());
    verify(scopeService, never()).getValidTeams(any());
  }

  @Test
  void given_allTeamsStep_whenRunningAudience_thenWholeScopeAudienceIsRecipient() throws Exception {
    // Arrange: the team and the player are only in the workflow scope, not in the simulation
    // audience (exercise.getTeams() stays empty), which all-teams mode used to read (#7884).
    Step readyStep = emailReadyStepInAllTeamsMode();
    User member = new User();
    member.setId("scope-member-1");
    Team scopeTeam = new Team();
    scopeTeam.setId("scope-team-1");
    scopeTeam.setName("Scope team");
    scopeTeam.setUsers(List.of(member));
    User scopePlayer = new User();
    scopePlayer.setId("scope-player-1");
    doReturn(List.of(scopeTeam)).when(scopeService).getValidTeams(any());
    doReturn(List.of(scopePlayer)).when(scopeService).getValidPlayers(any());
    doReturn(Set.of()).when(scopeService).getDeniedPlayerIds(any());
    doAnswer(invocation -> mock(ExecutionContext.class))
        .when(executionContextService)
        .executionContext(any(User.class), any(Inject.class), anyString());
    Exercise exercise = ExerciseFixture.createDefaultExercise();

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));
    assertNotNull(inject);
    inject.setExercise(exercise);
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    List<ExecutionContext> recipients =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "resolveAudienceRecipients", inject, readyStep);

    // Assert: all-teams mode targets the scope teams explicitly, so their members are enabled
    // on the simulation and receive the inject, and adds the scope's individual players.
    assertFalse(inject.isAllTeams());
    assertEquals(List.of("scope-team-1"), inject.getTeams().stream().map(Team::getId).toList());
    assertNotNull(recipients);
    assertEquals(2, recipients.size());
    verify(executionContextService).executionContext(member, inject, "Scope team");
    verify(executionContextService).executionContext(scopePlayer, inject, "Direct execution");
    verify(exerciseTeamUserService)
        .enableTargetedTeamMembers(exercise.getId(), List.of("scope-team-1"), Set.of());
  }

  @Test
  void given_allTeamsStepWithoutScopeTeam_whenBuildingInject_thenSimulationTeamsAreNotTargeted()
      throws Exception {
    // Arrange
    Step readyStep = emailReadyStepInAllTeamsMode();
    doReturn(List.of()).when(scopeService).getValidTeams(any());

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: all-teams mode only targets the scope teams, never the simulation teams; the
    // MISSING_AUDIENCE_TARGETS healthcheck flags this case before launch.
    assertNotNull(inject);
    assertFalse(inject.isAllTeams());
    assertTrue(inject.getTeams().isEmpty());
  }

  // ---------------------------------------------------------------------------
  // getInjectFromDataStep document attachments (inject_documents round-trip)
  // ---------------------------------------------------------------------------

  @Test
  void given_emailStepWithAttachment_whenBuildingInject_thenDocumentLinkSurvivesRoundTrip()
      throws Exception {
    // Arrange: the step data serializes the inject entity, so inject_documents holds full link
    // objects ({inject_id, document_id, document_attached, document_name}), not scalar ids.
    Document attachment = documentRepository.save(DocumentFixture.getDocumentJpeg());
    Step readyStep = emailReadyStep(List.of(), List.of(attachment));

    // Act: scope the run-path resolution to the current tenant, as the production queue run does.
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID));
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: the attachment round-trips and is re-parented onto the deserialized inject so the
    // cascade persist in run() can derive the @MapsId composite key.
    assertNotNull(inject);
    assertEquals(1, inject.getDocuments().size());
    InjectDocument link = inject.getDocuments().getFirst();
    assertEquals(attachment.getId(), link.getDocument().getId());
    assertTrue(link.isAttached());
    assertSame(inject, link.getInject());
  }

  @Test
  void given_stepDataWithScalarDocumentId_whenBuildingInject_thenDocumentIsResolved()
      throws Exception {
    // Arrange: defensive shape - a plain string document id instead of the link object.
    Document attachment = documentRepository.save(DocumentFixture.getDocumentJpeg());
    Step readyStep = emailReadyStep(List.of());
    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    data.putArray("inject_documents").add(attachment.getId());
    readyStep.setData(mapper.writeValueAsString(data));

    // Act: scope the run-path resolution to the current tenant, as the production queue run does.
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID));
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: the scalar form resolves too, with document_attached defaulting to true.
    assertNotNull(inject);
    assertEquals(1, inject.getDocuments().size());
    assertEquals(attachment.getId(), inject.getDocuments().getFirst().getDocument().getId());
    assertTrue(inject.getDocuments().getFirst().isAttached());
  }

  @Test
  void given_stepDataWithDeletedDocument_whenBuildingInject_thenAttachmentIsDropped()
      throws Exception {
    // Arrange: the document is deleted between step authoring and execution. Scope the transaction
    // to the current tenant first, as the production queue run does, so both the scoped delete and
    // the run-path resolution run under it (documents is v2-active: the inspector scopes deletes).
    Document attachment = documentRepository.save(DocumentFixture.getDocumentJpeg());
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID));
    Step readyStep = emailReadyStep(List.of(), List.of(attachment));
    documentRepository.delete(attachment);

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: a deleted attachment degrades to "no attachment" instead of failing the step.
    assertNotNull(inject);
    assertTrue(inject.getDocuments().isEmpty());
  }

  @Test
  void given_stepDataWithForeignTenantDocument_whenBuildingInject_thenAttachmentIsDropped()
      throws Exception {
    // Arrange: the step is authored under the current tenant, but its data references a document
    // persisted under ANOTHER tenant (stale or crafted step id). documents is v2-active, so the
    // statement inspector scopes the run-path JPQL resolution to the run's tenant; this test pins
    // that a foreign-tenant document is not resolved, so a disabled scope or a bypass of the
    // inspector would resolve it and fail here.
    Step readyStep = emailReadyStep(List.of());
    String currentTenantId = Tenant.DEFAULT_TENANT_UUID;
    // A bare tenant row is enough here (no provisioning side effects): the document only needs a
    // foreign tenant to be stamped with, and the run-path lookup only reads documents.
    Tenant foreignTenant =
        tenantRepository.save(TenantFixture.getTenant("inject-doc-isolation-" + UUID.randomUUID()));
    // documents is v2-active: the fixture stamps the default tenant, so the foreign document gets
    // the foreign tenant explicitly. The flushes write each row before the run scope is set.
    entityManager.flush();
    entityManager.clear();
    Document toSave = DocumentFixture.getDocumentJpeg();
    toSave.setTenant(foreignTenant);
    Document foreignDocument = documentRepository.save(toSave);
    entityManager.flush();
    entityManager.clear();
    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    ObjectNode link = mapper.createObjectNode();
    link.put("document_id", foreignDocument.getId());
    link.put("document_attached", true);
    data.putArray("inject_documents").add(link);
    readyStep.setData(mapper.writeValueAsString(data));

    // Act: deserialize through the real scoped run path. The run scope is the current tenant, set
    // with setScopeOnCurrentTransaction as the production queue run (TenantScopedTransaction) does,
    // so the inspector scopes the document JPQL query and drops the foreign-tenant attachment.
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(currentTenantId));
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: the foreign-tenant attachment degrades exactly like a deleted one - dropped, with
    // the step still executable - instead of leaking another tenant's document.
    assertNotNull(inject);
    assertTrue(inject.getDocuments().isEmpty());
  }

  // ---------------------------------------------------------------------------
  // getInjectFromDataStep injector resolution: explicit id vs auto-resolve from contract
  // ---------------------------------------------------------------------------

  @Test
  void
      given_payloadInjectWithNoExplicitInjectorId_whenBuildingInject_thenInjectorAutoResolvesFromContract()
          throws Exception {
    // Arrange: a payload-based inject (e.g. a command payload run through an OpenAEV agent asset)
    // never carries an explicit injectorId - InjectService/AtomicTestingService/SimulationInjectApi
    // all call injectUtils.resolveInjector(null, injectorContract) in that case, auto-resolving the
    // single injector linked to the contract. The serialized step data therefore holds an EXPLICIT
    // JSON null for "inject_injector" (Jackson never invokes MonoIdSerializer for a null field),
    // not a missing field - JsonNode#asText() on that null node returns the literal string "null",
    // which used to be mistaken for a real injector id and looked up verbatim (#7434 regression).
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    Step stepTemplate = injectExecutionStep.create(step, workflowTemplate).orElseThrow();
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    Step readyStep = injectExecutionStep.ready(stepTemplate, null, workflowRun).orElseThrow();

    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    data.putNull("inject_injector");
    readyStep.setData(mapper.writeValueAsString(data));

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: the injector is auto-resolved from the injector contract's linked injector instead
    // of failing with "Injector not found for injectorId null".
    assertNotNull(inject);
    assertNotNull(inject.getInjector());
    assertEquals(
        injectorContractSaved.getInjectors().stream().findFirst().orElseThrow().getId(),
        inject.getInjector().getId());
  }

  @Test
  void
      given_stepDataWithMissingInjectorField_whenBuildingInject_thenInjectorAutoResolvesFromContract()
          throws Exception {
    // Arrange: the field is absent altogether (not even serialized as null) - the same auto-resolve
    // fallback must still apply.
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());
    Step stepTemplate = injectExecutionStep.create(step, workflowTemplate).orElseThrow();
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    Step readyStep = injectExecutionStep.ready(stepTemplate, null, workflowRun).orElseThrow();

    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    data.remove("inject_injector");
    readyStep.setData(mapper.writeValueAsString(data));

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert
    assertNotNull(inject);
    assertNotNull(inject.getInjector());
    assertEquals(
        injectorContractSaved.getInjectors().stream().findFirst().orElseThrow().getId(),
        inject.getInjector().getId());
  }

  @Test
  @DisplayName(
      "given a ready step of tenant B and a scope of the default tenant and B should resolve the"
          + " injector reference in B")
  void given_readyStepOfTenantBAndScopeOfDefaultTenantAndB_should_resolveInjectorReferenceInB()
      throws Exception {
    // Arrange: an injector and a contract of tenant B, a ready step of B naming them, and a scope
    // that holds the default tenant too
    String defaultTenantId = Tenant.DEFAULT_TENANT_UUID;
    Tenant tenantB =
        tenantRepository.save(
            TenantFixture.getTenant("inject-execution-step-reader-" + UUID.randomUUID()));
    entityManager.flush();
    InjectorContract contractOfB = seedLinkedInjectorAndContractIn(tenantB);
    String injectorOfBId = contractOfB.getInjectors().getFirst().getId();
    tenantTx.setScopeOnCurrentTransaction(
        TxCtx.forTenants(List.of(defaultTenantId, tenantB.getId())));
    doReturn(contractOfB)
        .when(injectorContractService)
        .injectorContractInTenant(eq(contractOfB.getId()), eq(tenantB.getId()));
    String injectOfBJson =
        injectInputJson
            .replace(injectorContractSaved.getId(), contractOfB.getId())
            .replace(injectorContractSaved.getInjectors().getFirst().getId(), injectorOfBId);
    StepsCreateInput.StepInput stepInput =
        InjectExecutionStep.getInjectAsStepsCreateInput(
            mapper.readValue(injectOfBJson, InjectInput.class));
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    Exercise simulationOfB = ExerciseFixture.createDefaultExercise();
    simulationOfB.setTenant(tenantB);
    workflowTemplate.setSimulation(simulationOfB);
    Step stepTemplate = injectExecutionStep.create(stepInput, workflowTemplate).orElseThrow();
    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    Step readyStep = injectExecutionStep.ready(stepTemplate, null, workflowRun).orElseThrow();
    readyStep.setTenant(tenantB);
    // The queue run of a step is scoped to the step's tenant
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenantB.getId()));
    // The reader resolves references through the entity manager: watch which injector it asks for
    InjectExecutionStep target = AopTestUtils.getUltimateTargetObject(injectExecutionStep);
    Object beanEntityManager = ReflectionTestUtils.getField(target, "em");
    EntityManager readerEntityManager =
        mock(EntityManager.class, AdditionalAnswers.delegatesTo(entityManager));
    ReflectionTestUtils.setField(target, "em", readerEntityManager);

    // Act
    Inject inject;
    try {
      inject = ReflectionTestUtils.invokeMethod(target, "getInjectFromDataStep", readyStep);
    } finally {
      ReflectionTestUtils.setField(target, "em", beanEntityManager);
    }

    // Assert: the reader names the tenant of the step, not the default one
    verify(readerEntityManager)
        .getReference(Injector.class, ConnectorCompositeId.of(injectorOfBId, tenantB.getId()));
    verify(readerEntityManager, never())
        .getReference(Injector.class, ConnectorCompositeId.of(injectorOfBId, defaultTenantId));
    assertNotNull(inject);
    assertEquals(tenantB.getId(), inject.getTenant().getId());
    assertEquals(injectorOfBId, inject.getInjector().getId());
    assertEquals(tenantB.getId(), inject.getInjector().getTenantId());
  }

  // ---------------------------------------------------------------------------
  // getInjectFromDataStep mono-id collections (inject_communications /
  // inject_expectations round-trip) - #7414
  // ---------------------------------------------------------------------------

  @Test
  void
      given_stepDataWithObjectShapedCommunicationsAndExpectations_whenBuildingInject_thenNoDesyncAndTrailingFieldBinds()
          throws Exception {
    // Arrange: MultiModelSerializer writes inject_communications and inject_expectations as FULL
    // objects (each starting with its id property), yet both are read back through the scalar-only
    // MonoIdDeserializerHelper. Before #7414 the object was not consumed, so the collection
    // deserializer misread the object's first field name as the next element's id and desynced the
    // whole stream - corrupting every field that came after the collections. Craft that exact
    // shape and put a scalar field (inject_title) AFTER both collections: the trailing field is the
    // observable desync symptom.
    Step readyStep = emailReadyStep(List.of());
    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    data.remove("inject_communications");
    data.remove("inject_expectations");
    data.remove("inject_title");
    data.putArray("inject_communications")
        .addObject()
        .put("communication_id", "comm-1")
        .put("communication_subject", "Subject")
        .put("communication_from", "from@openaev.io")
        .put("communication_to", "to@openaev.io");
    data.putArray("inject_expectations")
        .addObject()
        .put("inject_expectation_id", "exp-1")
        .put("inject_expectation_name", "Prevention")
        .put("inject_expectation_type", "PREVENTION");
    // Trailing field, placed AFTER both object-shaped collections on purpose.
    data.put("inject_title", "desync sentinel title");
    readyStep.setData(mapper.writeValueAsString(data));

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert: no desync - the elements resolve by their id and the field AFTER the collections
    // still binds to its own value instead of being consumed by the misaligned array parsing.
    assertNotNull(inject);
    assertEquals("desync sentinel title", inject.getTitle());
    assertEquals(1, inject.getCommunications().size());
    assertEquals("comm-1", inject.getCommunications().getFirst().getId());
    assertEquals(1, inject.getExpectations().size());
    assertEquals("exp-1", inject.getExpectations().getFirst().getId());
  }

  @Test
  void
      given_stepDataWithScalarCommunicationAndExpectationIds_whenBuildingInject_thenElementsResolve()
          throws Exception {
    // Arrange: the defensive scalar shape (a plain string id per element) must keep working exactly
    // as before - the scalar path in the deserializer is unchanged by #7414.
    Step readyStep = emailReadyStep(List.of());
    ObjectNode data = (ObjectNode) mapper.readTree(readyStep.getData());
    data.remove("inject_communications");
    data.remove("inject_expectations");
    data.putArray("inject_communications").add("comm-scalar");
    data.putArray("inject_expectations").add("exp-scalar");
    // Trailing field, to prove the scalar path leaves the stream aligned too.
    data.remove("inject_title");
    data.put("inject_title", "scalar sentinel title");
    readyStep.setData(mapper.writeValueAsString(data));

    // Act
    Inject inject =
        ReflectionTestUtils.invokeMethod(
            injectExecutionStep, "getInjectFromDataStep", inTestTenant(readyStep));

    // Assert
    assertNotNull(inject);
    assertEquals("scalar sentinel title", inject.getTitle());
    assertEquals(1, inject.getCommunications().size());
    assertEquals("comm-scalar", inject.getCommunications().getFirst().getId());
    assertEquals(1, inject.getExpectations().size());
    assertEquals("exp-scalar", inject.getExpectations().getFirst().getId());
  }

  // ---------------------------------------------------------------------------
  // create - injector contract existence validation at authoring time (#7418)
  // ---------------------------------------------------------------------------

  @Test
  void create_shouldRejectWith400_whenInjectorContractDoesNotExist() throws Exception {
    // #7418: a stale client (or one racing the contract-delete tx) can reference an injector
    // contract that no longer exists. Authoring must reject it (BadRequestException -> 400) instead
    // of baking it into an un-runnable ghost step; the existence check is real (repository) so the
    // mocked injectorContractService return value is irrelevant here.
    String missingContractId = "missing-" + UUID.randomUUID();
    InjectInput injectInput =
        mapper.readValue(
            injectInputJson.replace(injectorContractSaved.getId(), missingContractId),
            InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    BadRequestException ex =
        assertThrows(
            BadRequestException.class, () -> injectExecutionStep.create(step, workflowTemplate));
    assertTrue(ex.getMessage().contains(missingContractId));
  }

  @Test
  void create_shouldKeepItsAnswer_whenTheWorkflowHasNeitherSimulationNorScenario()
      throws Exception {
    // create() refuses a workflow with no parent before stepData() runs, whatever the contract
    // is: moving the parent check ahead of the contract check inside stepData() leaves this answer
    // unchanged.
    String missingContractId = "missing-" + UUID.randomUUID();
    InjectInput injectInput =
        mapper.readValue(
            injectInputJson.replace(injectorContractSaved.getId(), missingContractId),
            InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();

    ChainingException ex =
        assertThrows(
            ChainingException.class, () -> injectExecutionStep.create(step, workflowTemplate));

    assertTrue(ex.getMessage().contains("Workflow has no simulation or scenario"));
  }

  @Test
  void stepData_shouldAnswerWith400_whenNeitherParentIsGivenAndTheContractDoesNotExist()
      throws Exception {
    // The parent tenant is read before the contract is looked up, so a step with neither parent
    // is refused by the parent check, not by the contract check. Both exceptions are client errors
    // that the REST layer answers with 400, so the status a caller sees does not change.
    String missingContractId = "missing-" + UUID.randomUUID();
    InjectInput injectInput =
        mapper.readValue(
            injectInputJson.replace(injectorContractSaved.getId(), missingContractId),
            InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ReflectionTestUtils.invokeMethod(
                    injectExecutionStep, "stepData", step, null, null));

    assertEquals("Exactly one of exercise or scenario should be present", ex.getMessage());
    assertEquals(
        HttpStatus.BAD_REQUEST, new RestBehavior().handleIllegalArgument(ex).getStatusCode());
    assertEquals(
        HttpStatus.BAD_REQUEST,
        new RestBehavior()
            .handleBadRequestException(new BadRequestException("missing"))
            .getStatusCode());
  }

  @Test
  void create_shouldSucceed_whenInjectorContractExists() throws Exception {
    // #7418: the happy path - the referenced contract exists in the tenant, so authoring proceeds.
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    Optional<Step> created = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(created.isPresent());
  }

  /**
   * Tests the update phase of an Inject Execution step.
   *
   * <p>This test verifies that:
   *
   * <ul>
   *   <li>A RUN step (InjectExecutionAction) can be updated using its inject execution status
   *   <li>Execution traces are correctly transformed into step output
   *   <li>The step output contains agent information and execution messages
   * </ul>
   *
   * <p>This ensures that execution results are properly exposed through the step output after an
   * inject run.
   */
  @Test
  public void updateTest() throws JsonProcessingException, ChainingException {
    // PREPARE
    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    mapper.readValue(injectInputJson, InjectInput.class);
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));
    // ACT
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    Workflow workflowRun = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    Optional<Step> stepReadyOpt =
        injectExecutionStep.ready(stepTemplate, "{\"input\" : \"do defined\"}", workflowRun);
    assertTrue(stepReadyOpt.isPresent());
    Step stepReady = stepReadyOpt.get();

    Optional<Step> stepReadyOpt2 = injectExecutionStep.run(inTestTenant(stepReady));
    assertTrue(stepReadyOpt2.isPresent());
    Step stepRun = stepReadyOpt2.get();

    stepRun.setStatus(StepStatus.RUN);
    Optional<Step> runUpdatedOpt = injectExecutionStep.update(stepRun);
    assertTrue(runUpdatedOpt.isPresent());
    Step runUpdated = runUpdatedOpt.get();

    // ASSERT
    assertNotNull(StepService.getField(runUpdated.getOutput(), "outputs.agent_id"));
    assertEquals("testValue", StepService.getField(runUpdated.getOutput(), "outputs.message.test"));
  }

  // -------------------
  // end() completion analysis: Status / ExecutionTraces / Expectation
  // -------------------

  /**
   * Builds a bare Step in RUN status carrying only the inject_id in its data, matching what end()
   * needs to resolve the underlying inject.
   */
  private Step stepRunForInject(String injectId) {
    Step stepRun = new Step();
    stepRun.setStatus(StepStatus.RUN);
    stepRun.setData("{\"inject_id\":\"" + injectId + "\"}");
    return stepRun;
  }

  private InjectStatus mockInjectStatus(ExecutionStatus name, boolean withTrace) {
    InjectStatus injectStatus = mock(InjectStatus.class);
    when(injectStatus.getName()).thenReturn(name);
    List<ExecutionTrace> traces =
        withTrace ? List.of(mock(ExecutionTrace.class)) : Collections.emptyList();
    when(injectStatus.getTraces()).thenReturn(traces);
    return injectStatus;
  }

  private static final String INJECT_TENANT_ID = "inject-tenant";

  private BaseInjectExpectation mockExpectation(boolean hasResult) {
    BaseInjectExpectation expectation = mock(BaseInjectExpectation.class);
    List<InjectExpectationResult> results =
        hasResult ? List.of(mock(InjectExpectationResult.class)) : Collections.emptyList();
    when(expectation.getResults()).thenReturn(results);
    return expectation;
  }

  @Test
  void given_terminalInjectWithTracesAndResolvedExpectations_should_endStep()
      throws ChainingException {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);

    Inject inject = mock(Inject.class);
    InjectStatus injectStatus = mockInjectStatus(ExecutionStatus.EXECUTED, true);
    when(inject.getStatus()).thenReturn(Optional.of(injectStatus));
    when(injectService.inject(injectId)).thenReturn(inject);
    List<BaseInjectExpectation> expectations = List.of(mockExpectation(true));
    when(inject.getTenant()).thenReturn(new Tenant(INJECT_TENANT_ID));
    when(injectExpectationService.findAllByInjectId(injectId, INJECT_TENANT_ID))
        .thenReturn(expectations);

    // ACT
    injectExecutionStep.end(stepRun);

    // ASSERT
    assertEquals(StepStatus.END, stepRun.getStatus());
  }

  @Test
  void given_terminalInjectWithPendingExpectation_should_keepStepRunning()
      throws ChainingException {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);

    Inject inject = mock(Inject.class);
    InjectStatus injectStatus = mockInjectStatus(ExecutionStatus.EXECUTED, true);
    when(inject.getStatus()).thenReturn(Optional.of(injectStatus));
    when(injectService.inject(injectId)).thenReturn(inject);
    // One resolved, one still pending -> not all resolved
    List<BaseInjectExpectation> expectations =
        List.of(mockExpectation(true), mockExpectation(false));
    when(inject.getTenant()).thenReturn(new Tenant(INJECT_TENANT_ID));
    when(injectExpectationService.findAllByInjectId(injectId, INJECT_TENANT_ID))
        .thenReturn(expectations);

    // ACT
    injectExecutionStep.end(stepRun);

    // ASSERT
    assertEquals(StepStatus.RUN, stepRun.getStatus());
  }

  @Test
  void given_stepNotInRunStatus_should_doNothing() throws ChainingException {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);
    stepRun.setStatus(StepStatus.END);

    // ACT
    injectExecutionStep.end(stepRun);

    // ASSERT
    verify(injectService, never()).inject(any());
    assertEquals(StepStatus.END, stepRun.getStatus());
  }

  @Test
  void given_injectStatusStillInProgress_should_keepStepRunning() throws ChainingException {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);

    Inject inject = mock(Inject.class);
    InjectStatus injectStatus = mockInjectStatus(ExecutionStatus.EXECUTING, true);
    when(inject.getStatus()).thenReturn(Optional.of(injectStatus));
    when(injectService.inject(injectId)).thenReturn(inject);

    // ACT
    injectExecutionStep.end(stepRun);

    // ASSERT
    assertEquals(StepStatus.RUN, stepRun.getStatus());
    verifyNoInteractions(injectExpectationService);
  }

  @Test
  void given_terminalStatusButNoExecutionTraces_should_keepStepRunning() throws ChainingException {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);

    Inject inject = mock(Inject.class);
    InjectStatus injectStatus = mockInjectStatus(ExecutionStatus.EXECUTED, false);
    when(inject.getStatus()).thenReturn(Optional.of(injectStatus));
    when(injectService.inject(injectId)).thenReturn(inject);
    List<BaseInjectExpectation> expectations = List.of(mockExpectation(true));
    when(inject.getTenant()).thenReturn(new Tenant(INJECT_TENANT_ID));
    when(injectExpectationService.findAllByInjectId(injectId, INJECT_TENANT_ID))
        .thenReturn(expectations);

    // ACT
    injectExecutionStep.end(stepRun);

    // ASSERT
    assertEquals(StepStatus.RUN, stepRun.getStatus());
  }

  @Test
  void given_noInjectStatusYet_should_keepStepRunning() {
    // ARRANGE
    String injectId = UUID.randomUUID().toString();
    Step stepRun = stepRunForInject(injectId);

    Inject inject = mock(Inject.class);
    when(inject.getStatus()).thenReturn(Optional.empty());
    when(injectService.inject(injectId)).thenReturn(inject);

    // ACT
    assertDoesNotThrow(() -> injectExecutionStep.end(stepRun));

    // ASSERT
    assertEquals(StepStatus.RUN, stepRun.getStatus());
    verifyNoInteractions(injectExpectationService);
  }

  public static InjectorContract getInjectorContract() throws JsonProcessingException {
    ObjectMapper mapper = new ObjectMapper();
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setContent(
        "{\"config\":{\"type\":\"openaev_implant\",\"expose\":true,\"label\":{\"en\":\"OpenAEV Implant\",\"fr\":\"OpenAEV Implant\"},\"color_dark\":\"#000000\",\"color_light\":\"#000000\"},\"label\":{\"en\":\"WHOAMI\",\"fr\":\"WHOAMI\"},\"manual\":false,\"fields\":[{\"key\":\"assets\",\"label\":\"Source assets\",\"mandatory\":false,\"readOnly\":false,\"mandatoryGroups\":[\"assets\",\"asset_groups\"],\"mandatoryConditionFields\":null,\"mandatoryConditionValues\":null,\"visibleConditionFields\":null,\"visibleConditionValues\":null,\"linkedFields\":[],\"linkedValues\":[],\"cardinality\":\"n\",\"defaultValue\":[],\"type\":\"asset\"},{\"key\":\"asset_groups\",\"label\":\"Source asset groups\",\"mandatory\":false,\"readOnly\":false,\"mandatoryGroups\":[\"assets\",\"asset_groups\"],\"mandatoryConditionFields\":null,\"mandatoryConditionValues\":null,\"visibleConditionFields\":null,\"visibleConditionValues\":null,\"linkedFields\":[],\"linkedValues\":[],\"cardinality\":\"n\",\"defaultValue\":[],\"type\":\"asset-group\"},{\"key\":\"obfuscator\",\"label\":\"Obfuscators\",\"mandatory\":false,\"readOnly\":false,\"mandatoryGroups\":null,\"mandatoryConditionFields\":null,\"mandatoryConditionValues\":null,\"visibleConditionFields\":null,\"visibleConditionValues\":null,\"linkedFields\":[],\"linkedValues\":[],\"cardinality\":\"1\",\"defaultValue\":[\"plain-text\"],\"choices\":[{\"label\":\"plain-text\",\"value\":\"plain-text\",\"information\":\"\"},{\"label\":\"base64\",\"value\":\"base64\",\"information\":\"CMD does not support base64 obfuscation\"}],\"type\":\"choice\"},{\"key\":\"expectations\",\"label\":\"Expectations\",\"mandatory\":false,\"readOnly\":false,\"mandatoryGroups\":null,\"mandatoryConditionFields\":null,\"mandatoryConditionValues\":null,\"visibleConditionFields\":null,\"visibleConditionValues\":null,\"linkedFields\":[],\"linkedValues\":[],\"cardinality\":\"n\",\"defaultValue\":[],\"availableExpectations\":[{\"expectation_type\":\"PREVENTION\",\"expectation_name\":\"Prevention\",\"expectation_description\":null,\"expectation_score\":100.0,\"expectation_expectation_group\":false,\"expectation_expiration_time\":21600,\"expectation_is_predefined\":true},{\"expectation_type\":\"DETECTION\",\"expectation_name\":\"Detection\",\"expectation_description\":null,\"expectation_score\":100.0,\"expectation_expectation_group\":false,\"expectation_expiration_time\":21600,\"expectation_is_predefined\":true}],\"type\":\"expectation\"}],\"variables\":[{\"key\":\"user\",\"label\":\"User that will receive the injection\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[{\"key\":\"user.id\",\"label\":\"Id of the user in the platform\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"user.email\",\"label\":\"Email of the user\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"user.firstname\",\"label\":\"First name of the user\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"user.lastname\",\"label\":\"Last name of the user\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"user.lang\",\"label\":\"Language of the user\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]}]},{\"key\":\"exercise\",\"label\":\"Exercise of the current injection\",\"type\":\"Object\",\"cardinality\":\"1\",\"children\":[{\"key\":\"exercise.id\",\"label\":\"Id of the user in the platform\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"exercise.name\",\"label\":\"Name of the exercise\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"exercise.description\",\"label\":\"Description of the exercise\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]}]},{\"key\":\"teams\",\"label\":\"List of team name for the injection\",\"type\":\"String\",\"cardinality\":\"n\",\"children\":[]},{\"key\":\"player_uri\",\"label\":\"Player interface platform link\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"challenges_uri\",\"label\":\"Challenges interface platform link\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"scoreboard_uri\",\"label\":\"Scoreboard interface platform link\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]},{\"key\":\"lessons_uri\",\"label\":\"Lessons learned interface platform link\",\"type\":\"String\",\"cardinality\":\"1\",\"children\":[]}],\"context\":{},\"contract_id\":\"73bfd988-b0bd-4740-bb7e-a6209a538835\",\"contract_attack_patterns_external_ids\":[],\"is_atomic_testing\":true,\"needs_executor\":true,\"platforms\":[\"MacOS\"],\"domains\":[{\"listened\":true,\"domain_id\":\"948e3cdc-c345-45dd-80cb-943804c09a3a\",\"domain_name\":\"Endpoint\",\"domain_color\":\"#389CFF\",\"domain_created_at\":\"2026-02-03T12:15:01.323228Z\",\"domain_updated_at\":\"2026-02-03T12:15:01.323228Z\"}]}");
    injectorContract.setConvertedContent(
        (ObjectNode) mapper.readTree(injectorContract.getContent()));
    injectorContract.setId("73bfd988-b0bd-4740-bb7e-a6209a538835");
    Map<String, String> labels = new HashMap<>();
    labels.put("en", "WHOAMI");
    labels.put("fr", "WHOAMI");
    injectorContract.setLabels(labels);
    injectorContract.setManual(false);
    Injector injector = new Injector();
    injector.setId("injectorId");
    injectorContract.addInjector(injector);
    injectorContract.setAtomicTesting(false);
    injectorContract.setCustom(false);
    injectorContract.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.MacOS});
    injectorContract.setNeedsExecutor(true);
    injectorContract.setImportAvailable(false);

    return injectorContract;
  }

  @Test
  public void given_mapperCondition_should_includeKeyTypeInStepInput()
      throws JsonProcessingException, ChainingException {
    // Arrange
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.Username))
            .key("expectations")
            .value("output.message.credentials")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // Act
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    // Assert
    assertEquals("[\"Username\"]", StepService.getField(stepTemplate.getInput(), "input.keyTypes"));
  }

  @Test
  public void given_mapperConditionWithoutSubtype_should_not_includeKeySubtypeInStepInput()
      throws JsonProcessingException, ChainingException {
    // Arrange
    InjectInput injectInput = mapper.readValue(injectInputJson, InjectInput.class);
    StepsCreateInput.StepInput step = InjectExecutionStep.getInjectAsStepsCreateInput(injectInput);

    ConditionCreateInput conditionMapper =
        ConditionCreateInput.builder()
            .keyTypes(List.of(PrimitiveType.IPv4))
            .key("target_ip")
            .value("output.message.ip")
            .type(ConditionType.MAPPER)
            .build();
    step.setConditions(Collections.singletonList(conditionMapper));

    Workflow workflowTemplate = WorkflowFixture.getDefaultWorkflowTemplate();
    workflowTemplate.setSimulation(ExerciseFixture.createDefaultExercise());

    // Act
    Optional<Step> stepTemplateOpt = injectExecutionStep.create(step, workflowTemplate);
    assertTrue(stepTemplateOpt.isPresent());
    Step stepTemplate = stepTemplateOpt.get();

    // Assert
    assertEquals("[\"IPv4\"]", StepService.getField(stepTemplate.getInput(), "input.keyTypes"));
    assertNull(StepService.getField(stepTemplate.getInput(), "input.keySubtype"));
  }

  @Test
  void given_injectWithoutStatus_whenGetCommand_thenReturnEmptyString() {
    // Arrange
    Inject inject = new Inject();

    // Act
    String command = ReflectionTestUtils.invokeMethod(injectExecutionStep, "getCommand", inject);

    // Assert
    assertEquals("", command);
  }

  @Test
  void given_injectWithPayloadCommands_whenGetCommand_thenResolvePayloadVariables() {
    // Arrange
    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    InjectorContract contract = new InjectorContract();
    Command payload = new Command();
    payload.setExecutor("bash");
    payload.setContent("echo #{var} && whoami #{user}");

    PayloadArgument varArg = new PayloadArgument();
    varArg.setType(PrimitiveType.Text);
    varArg.setKey("var");
    varArg.setDefaultValue("eva");

    PayloadArgument userArg = new PayloadArgument();
    userArg.setType(PrimitiveType.Username);
    userArg.setKey("user");
    userArg.setDefaultValue("admin");

    payload.setArguments(List.of(varArg, userArg));
    contract.setPayload(payload);
    inject.setInjectorContract(contract);

    // Act
    String command = ReflectionTestUtils.invokeMethod(injectExecutionStep, "getCommand", inject);

    // Assert
    assertEquals("echo eva && whoami admin", command);
  }

  @Test
  void given_injectWithoutStatus_whenGetExecutionTracesByEndpointIndex_thenReturnEmptyMap() {
    // Arrange
    Inject inject = new Inject();

    // Act
    Map<String, StringBuilder> tracesByEndpointSource =
        ReflectionTestUtils.invokeMethod(
            attackPathExecutionIngestionService, "getExecutionTracesByEndpointIndex", inject);

    // Assert
    assertNotNull(tracesByEndpointSource);
    assertTrue(tracesByEndpointSource.isEmpty());
  }

  @Test
  void given_injectWithInjector_whenGetExecutionTracesByEndpointIndex_thenGroupByInjectorId() {
    // Arrange
    Inject inject = new Inject();
    inject.setId("inject-1");
    Injector injector = new Injector();
    injector.setId("injector-1");
    inject.setInjector(injector);
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setNeedsExecutor(false);
    inject.setInjectorContract(injectorContract);
    Asset targetAsset = new Asset();
    targetAsset.setId("asset-1");
    inject.setAssets(List.of(targetAsset));
    inject.setContent(mapper.createObjectNode().put("target_selector", "assets"));

    ExecutionTrace firstTrace = new ExecutionTrace();
    firstTrace.setStatus(ExecutionTraceStatus.EXECUTED);
    firstTrace.setMessage("first");

    ExecutionTrace secondTrace = new ExecutionTrace();
    secondTrace.setStatus(ExecutionTraceStatus.ERROR);
    secondTrace.setMessage("second");

    InjectStatus status = new InjectStatus();
    status.addTrace(firstTrace);
    status.addTrace(secondTrace);
    inject.setStatus(status);

    // Act
    Map<String, StringBuilder> tracesByEndpointSource =
        ReflectionTestUtils.invokeMethod(
            attackPathExecutionIngestionService, "getExecutionTracesByEndpointIndex", inject);

    // Assert
    assertNotNull(tracesByEndpointSource);
    assertEquals(1, tracesByEndpointSource.size());
    String expectedIndex = AttackPathIds.executionNode("inject-1", "asset-1", "injector-1");
    assertTrue(tracesByEndpointSource.containsKey(expectedIndex));
    assertEquals(
        "EXECUTED first\nERROR second\n", tracesByEndpointSource.get(expectedIndex).toString());
  }

  @Test
  void
      given_injectWithoutInjector_whenGetExecutionTracesByEndpointIndex_thenGroupByAgentAndAsset() {
    // Arrange
    Inject inject = new Inject();
    inject.setId("inject-2");
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setNeedsExecutor(true);
    DnsResolution dnsResolution = new DnsResolution();
    dnsResolution.setHostname("target.local");
    injectorContract.setPayload(dnsResolution);
    inject.setInjectorContract(injectorContract);

    Endpoint assetOne = new Endpoint();
    assetOne.setId("asset-1");
    Agent agentOne = new Agent();
    agentOne.setId("agent-1");
    agentOne.setAsset(assetOne);

    Endpoint assetTwo = new Endpoint();
    assetTwo.setId("asset-2");
    Agent agentTwo = new Agent();
    agentTwo.setId("agent-2");
    agentTwo.setAsset(assetTwo);

    ExecutionTrace firstTrace = new ExecutionTrace();
    firstTrace.setAgent(agentOne);
    firstTrace.setAction(ExecutionTraceAction.EXECUTION);
    firstTrace.setStatus(ExecutionTraceStatus.EXECUTED);
    firstTrace.setMessage("first");

    ExecutionTrace secondTrace = new ExecutionTrace();
    secondTrace.setAgent(agentOne);
    secondTrace.setAction(ExecutionTraceAction.EXECUTION);
    secondTrace.setStatus(ExecutionTraceStatus.ERROR);
    secondTrace.setMessage("second");

    ExecutionTrace thirdTrace = new ExecutionTrace();
    thirdTrace.setAgent(agentTwo);
    thirdTrace.setAction(ExecutionTraceAction.EXECUTION);
    thirdTrace.setStatus(ExecutionTraceStatus.INFO);
    thirdTrace.setMessage("third");

    InjectStatus status = new InjectStatus();
    status.addTrace(firstTrace);
    status.addTrace(secondTrace);
    status.addTrace(thirdTrace);
    inject.setStatus(status);
    doReturn(
            new AgentsAndAssetsAgentless(
                Set.of(agentOne, agentTwo), Set.of(), new HashSet<>(), new HashSet<>()))
        .when(injectService)
        .getAgentsAndAgentlessAssetsByInject(inject);

    // Act
    Map<String, StringBuilder> tracesByEndpointSource =
        ReflectionTestUtils.invokeMethod(
            attackPathExecutionIngestionService, "getExecutionTracesByEndpointIndex", inject);

    // Assert
    assertNotNull(tracesByEndpointSource);
    assertEquals(2, tracesByEndpointSource.size());
    String expectedIndexAgentOne =
        AttackPathIds.executionNode("inject-2", "target.local", "agent-1");
    String expectedIndexAgentTwo =
        AttackPathIds.executionNode("inject-2", "target.local", "agent-2");
    assertEquals("first\nsecond\n", tracesByEndpointSource.get(expectedIndexAgentOne).toString());
    assertEquals("third\n", tracesByEndpointSource.get(expectedIndexAgentTwo).toString());
  }

  @Test
  void given_injectWithoutInjector_whenTraceHasNoAgent_thenSkipAgentlessTrace() {
    // Arrange
    Inject inject = new Inject();
    inject.setId("inject-3");
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setNeedsExecutor(true);
    DnsResolution dnsResolution = new DnsResolution();
    dnsResolution.setHostname("target.local");
    injectorContract.setPayload(dnsResolution);
    inject.setInjectorContract(injectorContract);

    Endpoint asset = new Endpoint();
    asset.setId("asset-1");
    Agent agent = new Agent();
    agent.setId("agent-1");
    agent.setAsset(asset);

    ExecutionTrace globalTrace = new ExecutionTrace();
    globalTrace.setAgent(null);
    globalTrace.setAction(ExecutionTraceAction.EXECUTION);
    globalTrace.setStatus(ExecutionTraceStatus.WARNING);
    globalTrace.setMessage("global warning");

    ExecutionTrace endpointTrace = new ExecutionTrace();
    endpointTrace.setAgent(agent);
    endpointTrace.setAction(ExecutionTraceAction.EXECUTION);
    endpointTrace.setStatus(ExecutionTraceStatus.EXECUTED);
    endpointTrace.setMessage("endpoint ok");

    InjectStatus status = new InjectStatus();
    status.addTrace(globalTrace);
    status.addTrace(endpointTrace);
    inject.setStatus(status);
    doReturn(
            new AgentsAndAssetsAgentless(Set.of(agent), Set.of(), new HashSet<>(), new HashSet<>()))
        .when(injectService)
        .getAgentsAndAgentlessAssetsByInject(inject);

    // Act
    Map<String, StringBuilder> tracesByEndpointSource =
        ReflectionTestUtils.invokeMethod(
            attackPathExecutionIngestionService, "getExecutionTracesByEndpointIndex", inject);

    // Assert
    assertNotNull(tracesByEndpointSource);
    assertEquals(1, tracesByEndpointSource.size());
    String expectedIndex = AttackPathIds.executionNode("inject-3", "target.local", "agent-1");
    assertTrue(tracesByEndpointSource.containsKey(expectedIndex));
    assertEquals("endpoint ok\n", tracesByEndpointSource.get(expectedIndex).toString());
  }

  @Test
  void given_stepCarryingItsInjectId_should_beAlreadyRun() {
    Step readyStep = new Step();
    readyStep.setData("{\"inject_title\":\"Scan\",\"inject_id\":\"inject-1\"}");

    assertTrue(injectExecutionStep.isAlreadyRun(readyStep));
  }

  @Test
  void given_stepWithoutInjectId_should_notBeAlreadyRun() {
    Step readyStep = new Step();
    readyStep.setData("{\"inject_title\":\"Scan\"}");

    assertFalse(injectExecutionStep.isAlreadyRun(readyStep));
  }
}

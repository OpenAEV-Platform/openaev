package io.openaev.api.expectations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.expectations.dto.ExpectationsDriftOutput;
import io.openaev.api.expectations.dto.ExpectationsRealignOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Scenario;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectRepository.ContractContent;
import io.openaev.database.repository.InjectRepository.InjectContractRef;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.expectation.ExpectationPropertiesConfig;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.utils.BulkDeleteChunkRunner;
import io.openaev.service.utils.BulkOperationMonitor;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Expectations drift detection and realignment")
class ExpectationsDriftServiceTest {

  private static final String SCENARIO_ID = "scenario-id";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Mock private InjectRepository injectRepository;
  @Mock private ScenarioRepository scenarioRepository;
  @Mock private ExerciseRepository exerciseRepository;
  @Mock private BulkOperationMonitor bulkOperationMonitor;
  @Mock private BulkDeleteChunkRunner chunkRunner;
  @Mock private PreviewFeatureService previewFeatureService;

  private ExpectationsDriftService service;

  @BeforeEach
  void setUp() {
    service =
        new ExpectationsDriftService(
            injectRepository,
            scenarioRepository,
            exerciseRepository,
            new InjectorContractContentUtils(
                ObjectMapperHelper.openAEVJsonMapper(), new ExpectationPropertiesConfig()),
            bulkOperationMonitor,
            chunkRunner,
            MAPPER,
            previewFeatureService);
  }

  // -- FIXTURES --

  private static ObjectNode expectationNode(
      String type, boolean group, int score, boolean predefined, String... platforms) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("expectation_type", type);
    node.put("expectation_name", "Expect " + type);
    node.put("expectation_score", score);
    node.put("expectation_expectation_group", group);
    node.put("expectation_is_predefined", predefined);
    if (platforms.length > 0) {
      ArrayNode platformsNode = MAPPER.createArrayNode();
      for (String platform : platforms) {
        platformsNode.add(platform);
      }
      node.set("expectation_expected_security_platform_types", platformsNode);
    }
    return node;
  }

  /** Contract whose content exposes an expectations field with the given available expectations. */
  private static InjectorContract contractWithExpectations(JsonNode... availableExpectations) {
    ObjectNode field = MAPPER.createObjectNode();
    field.put("key", "expectations");
    field.put("type", "expectation");
    ArrayNode available = MAPPER.createArrayNode();
    for (JsonNode expectation : availableExpectations) {
      available.add(expectation);
    }
    field.set("availableExpectations", available);
    ObjectNode content = MAPPER.createObjectNode();
    content.set("fields", MAPPER.createArrayNode().add(field));
    return contractWithContent(content);
  }

  /** Contract without any expectations field in its content. */
  private static InjectorContract contractWithoutExpectations() {
    ObjectNode field = MAPPER.createObjectNode();
    field.put("key", "title");
    field.put("type", "text");
    ObjectNode content = MAPPER.createObjectNode();
    content.set("fields", MAPPER.createArrayNode().add(field));
    return contractWithContent(content);
  }

  private static InjectorContract contractWithContent(ObjectNode content) {
    InjectorContract contract = new InjectorContract();
    contract.setId(UUID.randomUUID().toString());
    contract.setContent(content.toString());
    contract.setConvertedContent(content);
    return contract;
  }

  private static Inject injectWith(InjectorContract contract, JsonNode... storedExpectations) {
    Inject inject = new Inject();
    inject.setId(UUID.randomUUID().toString());
    inject.setInjectorContract(contract);
    if (storedExpectations.length > 0) {
      ArrayNode expectations = MAPPER.createArrayNode();
      for (JsonNode expectation : storedExpectations) {
        expectations.add(expectation);
      }
      ObjectNode content = MAPPER.createObjectNode();
      content.set("expectations", expectations);
      inject.setContent(content);
    }
    return inject;
  }

  /** The light read of an inject the drift report walks, built from the inject fixture. */
  private record ContractRef(String id, ObjectNode content, String contractId)
      implements InjectContractRef {
    @Override
    public String getId() {
      return id;
    }

    @Override
    public ObjectNode getContent() {
      return content;
    }

    @Override
    public String getContractId() {
      return contractId;
    }
  }

  private record RawContract(String id, String content) implements ContractContent {
    @Override
    public String getId() {
      return id;
    }

    @Override
    public String getContent() {
      return content;
    }
  }

  /** Stubs the light read of the scenario injects: their content and contract id, and contracts. */
  private void stubScenarioInjects(Inject... injects) {
    List<InjectContractRef> refs = new ArrayList<>();
    Map<String, ContractContent> contracts = new LinkedHashMap<>();
    for (Inject inject : injects) {
      InjectorContract contract = inject.getInjectorContract().orElse(null);
      refs.add(
          new ContractRef(
              inject.getId(), inject.getContent(), contract == null ? null : contract.getId()));
      if (contract != null) {
        contracts.put(contract.getId(), new RawContract(contract.getId(), contract.getContent()));
      }
    }
    lenient().when(injectRepository.findContractRefsByScenarioId(SCENARIO_ID)).thenReturn(refs);
    lenient()
        .when(injectRepository.findContractContentsByScenarioId(SCENARIO_ID))
        .thenReturn(List.copyOf(contracts.values()));
    Scenario scenario = new Scenario();
    scenario.setId(SCENARIO_ID);
    lenient().when(scenarioRepository.findById(SCENARIO_ID)).thenReturn(Optional.of(scenario));
    lenient().when(scenarioRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
  }

  private void stubChunkRunnerPassthrough() {
    lenient()
        .when(chunkRunner.call(any()))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
    when(chunkRunner.call(any(), any()))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
  }

  // -- DETECTION --

  @Test
  @DisplayName("No drift when stored expectations match the contract's predefined ones")
  void noDriftWhenAligned() {
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true),
            // Non-predefined expectations are not part of the template.
            expectationNode("MANUAL", false, 100, false));
    Inject inject =
        injectWith(
            contract,
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    stubScenarioInjects(inject);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftDetected()).isFalse();
    assertThat(output.driftedInjectCount()).isZero();
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("Drift detected when the contract gained a predefined expectation")
  void driftWhenContractGainedExpectation() {
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    Inject inject = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
    stubScenarioInjects(inject);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftDetected()).isTrue();
    assertThat(output.driftedInjectCount()).isEqualTo(1);
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("Ordering and tuning attributes (score, name) are not drift")
  void orderingAndTuningAttributesAreNotDrift() {
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", true, 100, true));
    // Stored in reverse order, with adjusted scores and names.
    ObjectNode tunedDetection = expectationNode("DETECTION", true, 50, true);
    tunedDetection.put("expectation_name", "Custom detection wording");
    Inject inject =
        injectWith(contract, tunedDetection, expectationNode("PREVENTION", false, 30, true));
    stubScenarioInjects(inject);

    assertThat(service.scenarioDrift(SCENARIO_ID).driftDetected()).isFalse();
  }

  @Test
  @DisplayName("A change of expected security platform types is drift")
  void securityPlatformTypeChangeIsDrift() {
    InjectorContract contract =
        contractWithExpectations(expectationNode("DETECTION", false, 100, true, "EDR", "SIEM"));
    Inject inject = injectWith(contract, expectationNode("DETECTION", false, 100, true, "SIEM"));
    stubScenarioInjects(inject);

    assertThat(service.scenarioDrift(SCENARIO_ID).driftDetected()).isTrue();
  }

  @Test
  @DisplayName("Injects without stored expectations follow the contract dynamically - no drift")
  void injectWithoutStoredExpectationsNeverDrifts() {
    InjectorContract contract =
        contractWithExpectations(expectationNode("PREVENTION", false, 100, true));
    Inject inject = injectWith(contract);
    stubScenarioInjects(inject);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftDetected()).isFalse();
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("An explicitly emptied expectations list is a customization - drift")
  void explicitlyEmptiedExpectationsListIsDrift() {
    // The user deliberately removed every expectation from the inject (the form persists an
    // explicit empty array). Execution respects that choice, so drift is how the divergence from
    // the contract template is surfaced - realignment being the opt-in way to restore it.
    InjectorContract contract =
        contractWithExpectations(expectationNode("PREVENTION", false, 100, true));
    Inject inject = injectWith(contract);
    ObjectNode content = MAPPER.createObjectNode();
    content.set("expectations", MAPPER.createArrayNode());
    inject.setContent(content);
    stubScenarioInjects(inject);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftDetected()).isTrue();
    assertThat(output.driftedInjectCount()).isEqualTo(1);
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("Injects whose contract has no expectations field are excluded from the report")
  void injectWithoutExpectationsContractIsExcluded() {
    Inject inject =
        injectWith(contractWithoutExpectations(), expectationNode("PREVENTION", false, 100, true));
    stubScenarioInjects(inject);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftDetected()).isFalse();
    assertThat(output.totalInjectCount()).isZero();
  }

  @Test
  @DisplayName("Injects without a contract are excluded from the report")
  void injectWithoutContractIsExcluded() {
    InjectorContract contract =
        contractWithExpectations(expectationNode("PREVENTION", false, 100, true));
    Inject drifted = injectWith(contract, expectationNode("DETECTION", false, 100, true));
    Inject contractless = injectWith(null, expectationNode("DETECTION", false, 100, true));
    stubScenarioInjects(drifted, contractless);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftedInjectCount()).isEqualTo(1);
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("A contract field without a key does not break the report")
  void contractFieldWithoutKeyIsSkipped() {
    ObjectNode keyless = MAPPER.createObjectNode().put("type", "text");
    ObjectNode content =
        (ObjectNode)
            contractWithExpectations(expectationNode("PREVENTION", false, 100, true))
                .getConvertedContent();
    ((ArrayNode) content.get("fields")).insert(0, keyless);
    InjectorContract contract = contractWithContent(content);
    Inject drifted = injectWith(contract, expectationNode("DETECTION", false, 100, true));
    stubScenarioInjects(drifted);

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftedInjectCount()).isEqualTo(1);
    assertThat(output.totalInjectCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("A contract shared by several injects is parsed once per report")
  void sharedContractIsParsedOnce() {
    InjectorContractContentUtils contentUtils =
        spy(
            new InjectorContractContentUtils(
                ObjectMapperHelper.openAEVJsonMapper(), new ExpectationPropertiesConfig()));
    service =
        new ExpectationsDriftService(
            injectRepository,
            scenarioRepository,
            exerciseRepository,
            contentUtils,
            bulkOperationMonitor,
            chunkRunner,
            MAPPER,
            previewFeatureService);
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    stubScenarioInjects(
        injectWith(contract, expectationNode("PREVENTION", false, 100, true)),
        injectWith(
            contract,
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true)),
        injectWith(contract, expectationNode("DETECTION", false, 100, true)));

    ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

    assertThat(output.driftedInjectCount()).isEqualTo(2);
    assertThat(output.totalInjectCount()).isEqualTo(3);
    verify(contentUtils, times(1)).readContent(anyString());
    verify(contentUtils, times(1)).getPredefinedExpectationNodes(any(JsonNode.class));
  }

  @Test
  @DisplayName("Drift report on a missing inject fails with element not found")
  void injectDriftThrowsWhenInjectMissing() {
    when(injectRepository.findById("missing")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.injectDrift("missing"))
        .isInstanceOf(ElementNotFoundException.class);
  }

  // -- REALIGNMENT --

  @Test
  @DisplayName("Realign overwrites drifted injects with the contract template at full score")
  void realignOverwritesDriftedInjects() {
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    Inject drifted = injectWith(contract, expectationNode("PREVENTION", false, 30, true));
    Inject aligned =
        injectWith(
            contract,
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    ObjectNode alignedContentBefore = aligned.getContent().deepCopy();
    stubScenarioInjects(drifted, aligned);
    stubChunkRunnerPassthrough();
    when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt())).thenReturn("op-1");
    when(injectRepository.updateContent(anyString(), any(), any())).thenReturn(1);

    ExpectationsRealignOutput output = service.realignScenario(TxCtx.missing(), SCENARIO_ID);

    assertThat(output.realignedInjectCount()).isEqualTo(1);
    // Only the drifted inject's content is written, with its realigned expectations.
    ArgumentCaptor<ObjectNode> written = ArgumentCaptor.forClass(ObjectNode.class);
    verify(injectRepository).updateContent(eq(drifted.getId()), written.capture(), any());
    verify(injectRepository, never()).updateContent(eq(aligned.getId()), any(), any());
    JsonNode expectations = written.getValue().get("expectations");
    assertThat(expectations).hasSize(2);
    expectations.forEach(
        expectation -> assertThat(expectation.get("expectation_score").asInt()).isEqualTo(100));
    // The already-aligned inject is untouched.
    assertThat(aligned.getContent()).isEqualTo(alignedContentBefore);
    // Realigned injects no longer drift.
    drifted.setContent(written.getValue());
    assertThat(service.hasDrift(drifted)).isFalse();
    verify(bulkOperationMonitor).start(TxCtx.missing(), "realign", "inject expectations", 1);
    verify(bulkOperationMonitor).progress("op-1", 1);
    verify(bulkOperationMonitor).complete("op-1");
    verify(bulkOperationMonitor, never()).fail(anyString());
  }

  @Test
  @DisplayName("Realign is a no-op when nothing drifted")
  void realignNoOpWhenNothingDrifted() {
    InjectorContract contract =
        contractWithExpectations(expectationNode("PREVENTION", false, 100, true));
    Inject aligned = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
    stubScenarioInjects(aligned);
    stubChunkRunnerPassthrough();

    ExpectationsRealignOutput output = service.realignScenario(TxCtx.missing(), SCENARIO_ID);

    assertThat(output.realignedInjectCount()).isZero();
    verifyNoInteractions(bulkOperationMonitor);
    verify(injectRepository, never()).updateContent(anyString(), any(), any());
    verify(injectRepository, never()).saveAll(any());
  }

  @Test
  @DisplayName(
      "Realign writes only the inject content and never re-saves the inject with its associations")
  void realignUpdatesContentOnlyWithoutMergingAssociations() {
    // #8645: re-saving the whole inject merged its asset groups, and one asset group row that
    // could no longer be loaded failed the realignment with a 500.
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    Inject drifted = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
    stubScenarioInjects(drifted);
    stubChunkRunnerPassthrough();
    when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt())).thenReturn("op-1");
    when(injectRepository.updateContent(anyString(), any(), any())).thenReturn(1);

    ExpectationsRealignOutput output = service.realignScenario(TxCtx.missing(), SCENARIO_ID);

    assertThat(output.realignedInjectCount()).isEqualTo(1);
    ArgumentCaptor<ObjectNode> content = ArgumentCaptor.forClass(ObjectNode.class);
    verify(injectRepository).updateContent(eq(drifted.getId()), content.capture(), any());
    assertThat(content.getValue().get("expectations")).hasSize(2);
    verify(injectRepository, never()).saveAll(any());
    verify(injectRepository, never()).save(any(Inject.class));
  }

  @Test
  @DisplayName(
      "Realign of an atomic testing saves the inject with its realigned content and no dismissal")
  void given_dismissedDriftedInject_should_saveItRealignedAndNoLongerDismissed() {
    // Arrange
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    Inject drifted = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
    drifted.setExpectationsDriftDismissed(true);
    when(injectRepository.findById(drifted.getId())).thenReturn(Optional.of(drifted));
    when(injectRepository.save(any(Inject.class))).thenAnswer(inv -> inv.getArgument(0));
    stubChunkRunnerPassthrough();
    when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt())).thenReturn("op-1");
    when(injectRepository.updateContent(anyString(), any(), any())).thenReturn(1);

    // Act
    ExpectationsRealignOutput output = service.realignInject(TxCtx.missing(), drifted.getId());

    // Assert
    assertThat(output.realignedInjectCount()).isEqualTo(1);
    ArgumentCaptor<ObjectNode> written = ArgumentCaptor.forClass(ObjectNode.class);
    InOrder order = inOrder(injectRepository);
    order.verify(injectRepository).updateContent(eq(drifted.getId()), written.capture(), any());
    order.verify(injectRepository).save(drifted);
    assertThat(drifted.getContent()).isEqualTo(written.getValue());
    assertThat(drifted.isExpectationsDriftDismissed()).isFalse();
    assertThat(service.hasDrift(drifted)).isFalse();
  }

  @Test
  @DisplayName("Realign marks the massive operation as failed when a chunk fails")
  void realignFailsMonitorOnError() {
    InjectorContract contract =
        contractWithExpectations(
            expectationNode("PREVENTION", false, 100, true),
            expectationNode("DETECTION", false, 100, true));
    Inject drifted = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
    stubScenarioInjects(drifted);
    stubChunkRunnerPassthrough();
    when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt())).thenReturn("op-1");
    when(injectRepository.updateContent(anyString(), any(), any()))
        .thenThrow(new IllegalStateException("boom"));

    assertThatThrownBy(() -> service.realignScenario(TxCtx.missing(), SCENARIO_ID))
        .isInstanceOf(IllegalStateException.class);

    verify(bulkOperationMonitor).fail("op-1");
    verify(bulkOperationMonitor, never()).complete(anyString());
  }

  @Nested
  @DisplayName("Logging expectations behind the LOGGING_EXPECTATION preview feature")
  class LoggingPreviewFeature {

    private void givenLoggingEnabled(boolean enabled) {
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION))
          .thenReturn(enabled);
    }

    @Test
    @DisplayName("A contract that gained a predefined Logging expectation is no drift when off")
    void given_contractGainedLogging_and_featureOff_should_not_reportDrift() {
      // Arrange
      givenLoggingEnabled(false);
      InjectorContract contract =
          contractWithExpectations(
              expectationNode("DETECTION", false, 100, true, "SIEM"),
              expectationNode("LOGGING", false, 100, true, "SIEM"));
      Inject inject = injectWith(contract, expectationNode("DETECTION", false, 100, true, "SIEM"));
      stubScenarioInjects(inject);

      // Act
      ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

      // Assert
      assertThat(output.driftDetected()).isFalse();
      assertThat(output.totalInjectCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("A stored Logging expectation the contract does not declare is no drift when off")
    void given_storedLogging_and_featureOff_should_not_reportDrift() {
      // Arrange
      givenLoggingEnabled(false);
      InjectorContract contract =
          contractWithExpectations(expectationNode("DETECTION", false, 100, true, "SIEM"));
      Inject inject =
          injectWith(
              contract,
              expectationNode("DETECTION", false, 100, true, "SIEM"),
              expectationNode("LOGGING", false, 100, true, "SIEM"));
      stubScenarioInjects(inject);

      // Act
      ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

      // Assert
      assertThat(output.driftDetected()).isFalse();
    }

    @Test
    @DisplayName("A contract that gained a predefined Logging expectation is drift when on")
    void given_contractGainedLogging_and_featureOn_should_reportDrift() {
      // Arrange
      givenLoggingEnabled(true);
      InjectorContract contract =
          contractWithExpectations(
              expectationNode("DETECTION", false, 100, true, "SIEM"),
              expectationNode("LOGGING", false, 100, true, "SIEM"));
      Inject inject = injectWith(contract, expectationNode("DETECTION", false, 100, true, "SIEM"));
      stubScenarioInjects(inject);

      // Act
      ExpectationsDriftOutput output = service.scenarioDrift(SCENARIO_ID);

      // Assert
      assertThat(output.driftDetected()).isTrue();
      assertThat(output.driftedInjectCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("The preview feature is read once per report, and only for a Logging expectation")
    void given_severalInjects_should_readFeatureOncePerReport_and_onlyForLogging() {
      // Arrange
      givenLoggingEnabled(false);
      InjectorContract withLogging =
          contractWithExpectations(
              expectationNode("DETECTION", false, 100, true),
              expectationNode("LOGGING", false, 100, true));
      InjectorContract withoutLogging =
          contractWithExpectations(expectationNode("DETECTION", false, 100, true));
      stubScenarioInjects(
          injectWith(withLogging, expectationNode("DETECTION", false, 100, true)),
          injectWith(withLogging, expectationNode("DETECTION", false, 100, true)),
          injectWith(withoutLogging, expectationNode("DETECTION", false, 100, true)));

      // Act
      service.scenarioDrift(SCENARIO_ID);

      // Assert
      verify(previewFeatureService, times(1)).isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION);
    }

    @Test
    @DisplayName("Realign leaves the Logging expectation out when off, as a new inject does")
    void given_featureOff_should_realignWithoutLogging() {
      // Arrange
      givenLoggingEnabled(false);
      InjectorContract contract =
          contractWithExpectations(
              expectationNode("PREVENTION", false, 100, true),
              expectationNode("DETECTION", false, 100, true),
              expectationNode("LOGGING", false, 100, true));
      Inject drifted = injectWith(contract, expectationNode("PREVENTION", false, 100, true));
      stubScenarioInjects(drifted);
      stubChunkRunnerPassthrough();
      when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt()))
          .thenReturn("op-1");
      when(injectRepository.updateContent(anyString(), any(), any())).thenReturn(1);

      // Act
      ExpectationsRealignOutput output = service.realignScenario(TxCtx.missing(), SCENARIO_ID);

      // Assert
      assertThat(output.realignedInjectCount()).isEqualTo(1);
      ArgumentCaptor<ObjectNode> content = ArgumentCaptor.forClass(ObjectNode.class);
      verify(injectRepository).updateContent(eq(drifted.getId()), content.capture(), any());
      assertThat(content.getValue().get("expectations"))
          .extracting(expectation -> expectation.get("expectation_type").asText())
          .containsExactlyInAnyOrder("PREVENTION", "DETECTION");
    }

    @Test
    @DisplayName("Realign keeps a stored Logging expectation when off, as the user cannot see it")
    void given_storedLogging_and_featureOff_should_keepItOnRealign() {
      // Arrange
      givenLoggingEnabled(false);
      InjectorContract contract =
          contractWithExpectations(
              expectationNode("PREVENTION", false, 100, true),
              expectationNode("DETECTION", false, 100, true));
      Inject drifted =
          injectWith(
              contract,
              expectationNode("PREVENTION", false, 100, true),
              expectationNode("LOGGING", false, 50, false, "SIEM"));
      stubScenarioInjects(drifted);
      stubChunkRunnerPassthrough();
      when(bulkOperationMonitor.start(any(), anyString(), anyString(), anyInt()))
          .thenReturn("op-1");
      when(injectRepository.updateContent(anyString(), any(), any())).thenReturn(1);

      // Act
      service.realignScenario(TxCtx.missing(), SCENARIO_ID);

      // Assert
      ArgumentCaptor<ObjectNode> content = ArgumentCaptor.forClass(ObjectNode.class);
      verify(injectRepository).updateContent(eq(drifted.getId()), content.capture(), any());
      JsonNode expectations = content.getValue().get("expectations");
      assertThat(expectations)
          .extracting(expectation -> expectation.get("expectation_type").asText())
          .as("The hidden Logging expectation must survive the realign untouched")
          .containsExactlyInAnyOrder("PREVENTION", "DETECTION", "LOGGING");
      assertThat(expectations)
          .filteredOn(expectation -> "LOGGING".equals(expectation.get("expectation_type").asText()))
          .singleElement()
          .extracting(expectation -> expectation.get("expectation_score").asInt())
          .isEqualTo(50);
    }
  }
}

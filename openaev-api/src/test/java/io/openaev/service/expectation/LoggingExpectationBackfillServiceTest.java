package io.openaev.service.expectation;

import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.DETECTION;
import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.LOGGING;
import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ExerciseStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.SecurityPlatform.SECURITY_PLATFORM_TYPE;
import io.openaev.database.model.Step;
import io.openaev.database.model.StepActionClass;
import io.openaev.database.model.StepStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Workflow;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.expectation.LoggingExpectationBackfillService.Backfilled;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Logging expectation backfill service tests")
@Transactional
@RecordApplicationEvents
class LoggingExpectationBackfillServiceTest extends IntegrationTest {

  @Autowired private LoggingExpectationBackfillService backfillService;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private PayloadService payloadService;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private StepRepository stepRepository;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private StepComposer stepComposer;
  @Autowired private ExerciseComposer simulationComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private TenantComposer tenantComposer;
  @Autowired private InjectorContractContentUtils injectorContractContentUtils;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @Autowired private ObjectMapper mapper;
  @Autowired private EntityManager entityManager;
  @Autowired private ApplicationEvents applicationEvents;

  private String originalDevFeatures;

  @BeforeEach
  void enableLogging() {
    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    injectorRepository.save(InjectorFixture.createDefaultPayloadInjector());
    setDevFeatures(PreviewFeature.LOGGING_EXPECTATION.getValue());
  }

  @AfterEach
  void restoreDevFeatures() {
    // The config bean is shared by the Spring context: restore the flags of the test profile
    setDevFeatures(originalDevFeatures);
  }

  private void setDevFeatures(String devFeatures) {
    openAEVConfig.setEnabledDevFeatures(devFeatures);
    Optional.ofNullable(cacheManager.getCache("global")).ifPresent(Cache::clear);
  }

  private String tenantId() {
    return Tenant.DEFAULT_TENANT_UUID;
  }

  private InjectorContract persistContractOfferingLogging() {
    Payload payload = PayloadFixture.createDefaultCommand();
    payload.setExpectations(new EXPECTATION_TYPE[] {PREVENTION, DETECTION, LOGGING});
    payload.setExpectedSecurityPlatforms(
        new HashMap<>(
            Map.of(
                DETECTION, List.of(SECURITY_PLATFORM_TYPE.SIEM),
                LOGGING, List.of(SECURITY_PLATFORM_TYPE.SIEM))));
    payloadComposer.forPayload(payload).persist();
    InjectorContract contract =
        payloadService.synchroniseInjectorContractBasedOnPayload(
            payload, List.of(), new HashSet<>(), new HashSet<>());
    assertTrue(backfillService.offersLogging(contract), "The contract must offer Logging");
    return contract;
  }

  /** The contract's predefined expectations, without Logging: an inject saved before it. */
  private ArrayNode detectionAndPrevention(InjectorContract contract) {
    ArrayNode expectations = mapper.createArrayNode();
    injectorContractContentUtils.getPredefinedExpectationNodes(contract).stream()
        .filter(node -> !LOGGING.name().equals(node.path("expectation_type").asText()))
        .forEach(node -> expectations.add(node.deepCopy()));
    return expectations;
  }

  private Inject newInject(InjectorContract contract, ArrayNode expectations) {
    Inject inject = InjectFixture.createInject(contract, "Inject");
    ObjectNode content = mapper.createObjectNode();
    if (expectations != null) {
      content.set(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS, expectations);
    }
    inject.setContent(content);
    return inject;
  }

  private Inject persistInject(InjectorContract contract, ArrayNode expectations) {
    return injectRepository.save(newInject(contract, expectations));
  }

  private Exercise persistSimulation(ExerciseStatus status) {
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    simulation.setStatus(status);
    return simulationComposer.forExercise(simulation).persist().get();
  }

  private Step newTemplateStep(InjectorContract contract) {
    ObjectNode data = mapper.createObjectNode();
    data.putObject("inject_injector_contract").put("injector_contract_id", contract.getId());
    data.putObject("inject_content")
        .set(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS, detectionAndPrevention(contract));
    return Step.builder()
        .stepAction(StepActionClass.INJECT_EXECUTION)
        .status(StepStatus.TEMPLATE)
        .data(data.toString())
        .build();
  }

  // The service writes the inject content with a bulk update: read the rows back from the
  // database, not from the session.
  private JsonNode reloadExpectations(Inject inject) {
    entityManager.flush();
    entityManager.clear();
    return injectRepository
        .findById(inject.getId())
        .orElseThrow()
        .getContent()
        .get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS);
  }

  private JsonNode reloadStepExpectations(String stepId) {
    entityManager.flush();
    entityManager.clear();
    try {
      return mapper
          .readTree(stepRepository.findById(stepId).orElseThrow().getData())
          .path("inject_content")
          .get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Set<String> types(JsonNode expectations) {
    Set<String> types = new HashSet<>();
    if (expectations != null) {
      expectations.forEach(node -> types.add(node.path("expectation_type").asText()));
    }
    return types;
  }

  private static final Set<String> WITHOUT_LOGGING = Set.of("PREVENTION", "DETECTION");
  private static final Set<String> WITH_LOGGING = Set.of("PREVENTION", "DETECTION", "LOGGING");

  @Nested
  @DisplayName("Injects storing their expectations")
  class Injects {

    @Test
    @DisplayName("Should add the contract's Logging, with its platforms and a full score")
    void given_injectStoringDetectionAndPrevention_should_addContractLogging() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject inject = persistInject(contract, detectionAndPrevention(contract));

      // Act
      Backfilled backfilled = backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(1, backfilled.injects());
      JsonNode expectations = reloadExpectations(inject);
      assertEquals(WITH_LOGGING, types(expectations));
      JsonNode logging =
          StreamSupport.stream(expectations.spliterator(), false)
              .filter(node -> "LOGGING".equals(node.path("expectation_type").asText()))
              .findFirst()
              .orElseThrow();
      assertEquals(
          "SIEM", logging.path("expectation_expected_security_platform_types").get(0).asText());
      assertEquals(100, logging.path("expectation_score").asInt());
    }

    @Test
    @DisplayName("Should leave the injects that need no Logging untouched")
    void given_injectsNeedingNoLogging_should_leaveThemUntouched() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject followingContract = persistInject(contract, null);
      ArrayNode allOfContract = mapper.createArrayNode();
      injectorContractContentUtils
          .getPredefinedExpectationNodes(contract)
          .forEach(node -> allOfContract.add(node.deepCopy()));
      Inject alreadyLogging = persistInject(contract, allOfContract);
      ArrayNode manualOnly = mapper.createArrayNode();
      manualOnly.addObject().put("expectation_type", "MANUAL").put("expectation_score", 100);
      Inject withoutTrigger = persistInject(contract, manualOnly);

      // Act
      Backfilled backfilled = backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(0, backfilled.injects());
      assertNull(reloadExpectations(followingContract));
      assertEquals(allOfContract.size(), reloadExpectations(alreadyLogging).size());
      assertEquals(Set.of("MANUAL"), types(reloadExpectations(withoutTrigger)));
    }
  }

  @Nested
  @DisplayName("Writes alongside users and open pages")
  class Writes {

    @Test
    @DisplayName("Should publish the update event of each inject it gives Logging to")
    void given_injectGettingLogging_should_publishItsUpdateEvent() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject inject = persistInject(contract, detectionAndPrevention(contract));
      persistInject(contract, null);
      entityManager.flush();
      applicationEvents.clear();

      // Act
      backfillService.addLogging(tenantId(), contract);

      // Assert
      List<BaseEvent> updates =
          applicationEvents.stream(BaseEvent.class)
              .filter(event -> ModelBaseListener.DATA_UPDATE.equals(event.getType()))
              .filter(event -> event.getInstance() instanceof Inject)
              .toList();
      assertEquals(
          List.of(inject.getId()),
          updates.stream().map(event -> event.getInstance().getId()).toList());
      assertEquals(
          WITH_LOGGING,
          types(
              updates
                  .getFirst()
                  .getInstanceData()
                  .path("inject_content")
                  .get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS)));
    }

    @Test
    @DisplayName("Should not overwrite an inject saved after its content was read")
    void given_injectSavedAfterRead_should_notOverwriteIt() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject inject = persistInject(contract, detectionAndPrevention(contract));
      entityManager.flush();
      InjectRepository.InjectContent read =
          injectRepository.findContentsByIds(List.of(inject.getId())).getFirst();
      injectRepository.updateUpdatedAt(inject.getId(), read.getUpdatedAt().plusSeconds(1));

      // Act
      int written =
          injectRepository.updateContentIfNotSavedSince(
              inject.getId(), mapper.createObjectNode(), read.getUpdatedAt(), Instant.now());

      // Assert
      assertEquals(0, written);
      assertEquals(WITHOUT_LOGGING, types(reloadExpectations(inject)));
    }
  }

  @Nested
  @DisplayName("Injects of scenarios and simulations")
  class SimulationStatus {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = ExerciseStatus.class,
        names = {"FINISHED", "CANCELED"})
    @DisplayName("Should leave the injects of an ended simulation untouched")
    void given_injectOfEndedSimulation_should_leaveItUntouched(ExerciseStatus status) {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject inject = newInject(contract, detectionAndPrevention(contract));
      inject.setExercise(persistSimulation(status));
      injectRepository.save(inject);

      // Act
      backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(WITHOUT_LOGGING, types(reloadExpectations(inject)));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = ExerciseStatus.class,
        names = {"SCHEDULED", "RUNNING", "PAUSED"})
    @DisplayName("Should add Logging to the injects of a simulation not ended yet")
    void given_injectOfSimulationNotEnded_should_addLogging(ExerciseStatus status) {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject inject = newInject(contract, detectionAndPrevention(contract));
      inject.setExercise(persistSimulation(status));
      injectRepository.save(inject);

      // Act
      backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(WITH_LOGGING, types(reloadExpectations(inject)));
    }

    @Test
    @DisplayName("Should add Logging to a scenario inject")
    void given_scenarioInject_should_addLogging() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Scenario scenario =
          scenarioComposer.forScenario(ScenarioFixture.getScenario()).persist().get();
      Inject inject = newInject(contract, detectionAndPrevention(contract));
      inject.setScenario(scenario);
      injectRepository.save(inject);

      // Act
      backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(WITH_LOGGING, types(reloadExpectations(inject)));
    }
  }

  @Nested
  @DisplayName("Step templates of the chaining logic maps")
  class Steps {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = ExerciseStatus.class,
        names = {"FINISHED", "CANCELED"})
    @DisplayName("Should leave the step templates of an ended simulation untouched")
    void given_stepOfEndedSimulation_should_leaveItUntouched(ExerciseStatus status) {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Exercise simulation = ExerciseFixture.createDefaultExercise();
      simulation.setStatus(status);
      Workflow workflow =
          workflowComposer
              .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
              .withSimulation(simulationComposer.forExercise(simulation))
              .withStep(stepComposer.forStep(newTemplateStep(contract)))
              .persist()
              .get();
      String stepId = workflow.getSteps().getFirst().getId();

      // Act
      Backfilled backfilled = backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(0, backfilled.steps());
      assertEquals(WITHOUT_LOGGING, types(reloadStepExpectations(stepId)));
    }

    @Test
    @DisplayName("Should add Logging to a scenario step template")
    void given_scenarioStep_should_addLogging() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Workflow workflow =
          workflowComposer
              .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
              .withScenario(scenarioComposer.forScenario(ScenarioFixture.getScenario()))
              .withStep(stepComposer.forStep(newTemplateStep(contract)))
              .persist()
              .get();
      String stepId = workflow.getSteps().getFirst().getId();

      // Act
      Backfilled backfilled = backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(1, backfilled.steps());
      assertEquals(WITH_LOGGING, types(reloadStepExpectations(stepId)));
    }
  }

  @Nested
  @DisplayName("Tenant isolation")
  class TenantIsolation {

    @Test
    @DisplayName("Should leave another tenant's inject and step of the same contract id untouched")
    void given_sameContractIdInAnotherTenant_should_leaveItsInjectAndStepUntouched() {
      // Arrange
      InjectorContract contract = persistContractOfferingLogging();
      Inject ownInject = persistInject(contract, detectionAndPrevention(contract));
      String ownStepId =
          workflowComposer
              .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
              .withScenario(scenarioComposer.forScenario(ScenarioFixture.getScenario()))
              .withStep(stepComposer.forStep(newTemplateStep(contract)))
              .persist()
              .get()
              .getSteps()
              .getFirst()
              .getId();
      Tenant otherTenant =
          tenantComposer
              .forTenant(TenantFixture.getTenant("logging-backfill-other"))
              .persist()
              .get();
      // Built-in contracts repeat their id in every tenant: the other tenant holds a copy.
      InjectorContract otherContract = InjectorContractFixture.createDefaultInjectorContract();
      otherContract.clearInjectors();
      otherContract.setId(contract.getId());
      otherContract.setTenant(otherTenant);
      otherContract.setContent(contract.getContent());
      otherContract.setConvertedContent(contract.getConvertedContent());
      injectorContractComposer.forInjectorContract(otherContract).persist();
      Inject otherInject = newInject(otherContract, detectionAndPrevention(contract));
      otherInject.setTenant(otherTenant);
      injectRepository.save(otherInject);
      Exercise otherSimulation = ExerciseFixture.createDefaultExercise();
      otherSimulation.setTenant(otherTenant);
      Workflow otherWorkflow =
          workflowComposer
              .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
              .withSimulation(simulationComposer.forExercise(otherSimulation))
              .withStep(stepComposer.forStep(newTemplateStep(contract)))
              .persist()
              .get();
      String otherStepId = otherWorkflow.getSteps().getFirst().getId();
      entityManager.flush();
      // A scope holding both tenants: only the tenant argument keeps the backfill to its own.
      DefaultTenantScopeTestListener.setAmbientScope(
          entityManager, tenantId() + "," + otherTenant.getId());

      // Act
      Backfilled backfilled = backfillService.addLogging(tenantId(), contract);

      // Assert
      assertEquals(new Backfilled(1, 1), backfilled);
      assertEquals(WITH_LOGGING, types(reloadExpectations(ownInject)));
      assertEquals(WITH_LOGGING, types(reloadStepExpectations(ownStepId)));
      assertEquals(WITHOUT_LOGGING, types(reloadExpectations(otherInject)));
      assertEquals(WITHOUT_LOGGING, types(reloadStepExpectations(otherStepId)));
    }
  }
}

package io.openaev.service.expectation;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Step;
import io.openaev.database.repository.InjectRepository;
import io.openaev.service.chaining.StepService;
import io.openaev.service.expectation.LoggingExpectationBackfillService.Backfilled;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
@DisplayName("Logging expectation backfill racing an inject edit")
class LoggingExpectationBackfillServiceWriteTest {

  private static final String TENANT_ID = "tenant";
  private static final String INJECT_ID = "inject";
  private static final Instant READ_AT = Instant.parse("2026-12-01T10:00:00Z");

  @Mock private InjectRepository injectRepository;
  @Mock private StepService stepService;
  @Mock private InjectorContractContentUtils injectorContractContentUtils;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private EntityManager entityManager;

  @Spy private ObjectMapper mapper = new ObjectMapper();
  @InjectMocks private LoggingExpectationBackfillService backfillService;
  // Test data is built apart from the spied mapper, which Mockito forbids calling while stubbing.
  private final ObjectMapper json = new ObjectMapper();
  private InjectorContract contract;

  @BeforeEach
  void setUp() {
    contract = InjectorContractFixture.createDefaultInjectorContract();
    when(injectorContractContentUtils.getPredefinedExpectationNodes(contract))
        .thenReturn(List.of(expectation("DETECTION"), expectation("LOGGING")));
    when(injectRepository.findInjectIdsByTenantIdAndInjectorContractIdsOutsideEndedSimulations(
            TENANT_ID, List.of(contract.getId())))
        .thenReturn(List.of(INJECT_ID));
  }

  private ObjectNode expectation(String type) {
    return json.createObjectNode().put("expectation_type", type);
  }

  private ObjectNode contentExpectingDetection(String title) {
    ObjectNode content = json.createObjectNode().put("title", title);
    content.putArray(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS).add(expectation("DETECTION"));
    return content;
  }

  private static InjectRepository.InjectContent stored(ObjectNode content, Instant updatedAt) {
    return new InjectRepository.InjectContent() {
      @Override
      public String getId() {
        return INJECT_ID;
      }

      @Override
      public ObjectNode getContent() {
        return content;
      }

      @Override
      public Instant getUpdatedAt() {
        return updatedAt;
      }
    };
  }

  private static Set<String> types(JsonNode content) {
    Set<String> types = new HashSet<>();
    content
        .get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS)
        .forEach(node -> types.add(node.path("expectation_type").asText()));
    return types;
  }

  @Test
  @DisplayName("Should add Logging on top of an edit saved between its read and its write")
  void given_injectSavedBetweenReadAndWrite_should_keepTheEditAndAddLogging() {
    // Arrange
    Instant savedAt = READ_AT.plusSeconds(1);
    when(injectRepository.findContentsByIds(List.of(INJECT_ID)))
        .thenReturn(
            List.of(stored(contentExpectingDetection("read"), READ_AT)),
            List.of(stored(contentExpectingDetection("edited"), savedAt)));
    when(injectRepository.updateContentIfNotSavedSince(eq(INJECT_ID), any(), eq(READ_AT), any()))
        .thenReturn(0);
    when(injectRepository.updateContentIfNotSavedSince(eq(INJECT_ID), any(), eq(savedAt), any()))
        .thenReturn(1);

    // Act
    Backfilled backfilled = backfillService.addLogging(TENANT_ID, contract);

    // Assert
    assertEquals(new Backfilled(1, 0), backfilled);
    ArgumentCaptor<ObjectNode> written = ArgumentCaptor.forClass(ObjectNode.class);
    verify(injectRepository)
        .updateContentIfNotSavedSince(eq(INJECT_ID), written.capture(), eq(savedAt), any());
    assertEquals("edited", written.getValue().path("title").asText());
    assertEquals(Set.of("DETECTION", "LOGGING"), types(written.getValue()));
  }

  @Test
  @DisplayName("Should leave an inject that keeps changing as it is")
  void given_injectSavedBeforeEveryWrite_should_leaveItAsItIs() {
    // Arrange
    when(injectRepository.findContentsByIds(List.of(INJECT_ID)))
        .thenReturn(
            List.of(stored(contentExpectingDetection("first"), READ_AT)),
            List.of(stored(contentExpectingDetection("second"), READ_AT.plusSeconds(1))),
            List.of(stored(contentExpectingDetection("third"), READ_AT.plusSeconds(2))),
            List.of(stored(contentExpectingDetection("fourth"), READ_AT.plusSeconds(3))));
    when(injectRepository.updateContentIfNotSavedSince(eq(INJECT_ID), any(), any(), any()))
        .thenReturn(0);

    // Act
    Backfilled backfilled = backfillService.addLogging(TENANT_ID, contract);

    // Assert
    assertEquals(new Backfilled(0, 0), backfilled);
    verify(injectRepository, times(3))
        .updateContentIfNotSavedSince(eq(INJECT_ID), any(), any(), any());
  }

  @Test
  @DisplayName("Should skip an inject deleted between its read and its write")
  void given_injectDeletedBetweenReadAndWrite_should_skipIt() {
    // Arrange
    when(injectRepository.findContentsByIds(List.of(INJECT_ID)))
        .thenReturn(List.of(stored(contentExpectingDetection("read"), READ_AT)), List.of());
    when(injectRepository.updateContentIfNotSavedSince(eq(INJECT_ID), any(), any(), any()))
        .thenReturn(0);

    // Act
    Backfilled backfilled = backfillService.addLogging(TENANT_ID, contract);

    // Assert
    assertEquals(new Backfilled(0, 0), backfilled);
  }

  @Test
  @DisplayName("Should add Logging to a step template on top of the edit its locked reload sees")
  void given_stepSavedBeforeItsLock_should_keepTheEditAndAddLogging() throws Exception {
    // Arrange
    Step step = Step.builder().data(stepData("read")).build();
    when(stepService.findTemplateStepsOutsideEndedSimulationsByContract(
            TENANT_ID, contract.getId()))
        .thenReturn(List.of(step));
    doAnswer(
            invocation -> {
              step.setData(stepData("edited"));
              return null;
            })
        .when(entityManager)
        .refresh(step, LockModeType.PESSIMISTIC_WRITE);

    // Act
    Backfilled backfilled = backfillService.addLogging(TENANT_ID, contract);

    // Assert
    assertEquals(new Backfilled(0, 1), backfilled);
    JsonNode content = json.readTree(step.getData()).path("inject_content");
    assertEquals("edited", content.path("title").asText());
    assertEquals(Set.of("DETECTION", "LOGGING"), types(content));
    verify(stepService).saveSteps(List.of(step));
  }

  private String stepData(String title) {
    ObjectNode data = json.createObjectNode();
    data.set("inject_content", contentExpectingDetection(title));
    return data.toString();
  }
}

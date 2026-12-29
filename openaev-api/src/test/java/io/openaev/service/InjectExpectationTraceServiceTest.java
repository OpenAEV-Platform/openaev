package io.openaev.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Collector;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationTrace;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationTraceRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.rest.inject_expectation_trace.form.InjectExpectationTraceCountOutput;
import io.openaev.rest.inject_expectation_trace.form.InjectExpectationTraceInput;
import io.openaev.telemetry.metric_collectors.ResultsMetricCollector;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InjectExpectationTraceServiceTest {

  @Mock private InjectExpectationTraceRepository injectExpectationTraceRepository;
  @Mock private SecurityPlatformRepository securityPlatformRepository;
  @Mock private CollectorRepository collectorRepository;
  @Mock private InjectExpectationRepository injectExpectationRepository;
  @Mock private ResultsMetricCollector resultsMetricCollector;
  @Spy private ObjectMapper objectMapper = new ObjectMapper();
  @Mock private InjectExpectationService injectExpectationService;

  @InjectMocks private InjectExpectationTraceService injectExpectationTraceService;

  private InjectExpectationTrace injectExpectationTrace;
  private SecurityPlatform securityPlatform;
  private String injectExpectationId;
  private String securityPlatformId;
  private String expectationResultSourceType;

  @BeforeEach
  void setUp() {
    injectExpectationId = UUID.randomUUID().toString();
    securityPlatformId = UUID.randomUUID().toString();
    expectationResultSourceType = "TYPE";

    BaseInjectExpectation baseInjectExpectation = new BaseInjectExpectation();
    baseInjectExpectation.setId(injectExpectationId);

    securityPlatform = new SecurityPlatform();
    securityPlatform.setId(securityPlatformId);

    injectExpectationTrace = new InjectExpectationTrace();
    injectExpectationTrace.setId(UUID.randomUUID().toString());
    injectExpectationTrace.setInjectExpectation(baseInjectExpectation);
    injectExpectationTrace.setSecurityPlatform(securityPlatform);
    injectExpectationTrace.setAlertDate(Instant.now());
    injectExpectationTrace.setAlertLink("http://test-link.com");
    injectExpectationTrace.setAlertName("Test Alert");
  }

  @Test
  void getInjectExpectationTracesFromCollector_Success() {
    // Arrange
    List<InjectExpectationTrace> expectedTraces = Collections.singletonList(injectExpectationTrace);
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(expectedTraces);

    // Act
    List<InjectExpectationTrace> result =
        injectExpectationTraceService.getInjectExpectationTracesFromCollector(
            injectExpectationId, securityPlatformId);

    // Assert
    assertNotNull(result);
    assertEquals(1, result.size());
    assertEquals(injectExpectationTrace, result.get(0));
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
  }

  @Test
  void getInjectExpectationTracesFromCollector_EmptyResult() {
    // Arrange
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(Collections.emptyList());

    // Act
    List<InjectExpectationTrace> result =
        injectExpectationTraceService.getInjectExpectationTracesFromCollector(
            injectExpectationId, securityPlatformId);

    // Assert
    assertNotNull(result);
    assertTrue(result.isEmpty());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
  }

  @Test
  void getAlertLinksNumber_Success() {
    // Arrange
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(
            List.of(injectExpectationTrace, buildTrace("Other Alert", "http://other-link.com")));

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, securityPlatformId, expectationResultSourceType);

    // Assert
    assertEquals(2L, result.count());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
  }

  @Test
  @DisplayName("given a truncated duplicate should flag the count as truncated")
  void given_truncatedDuplicateTrace_should_flagTheCountAsTruncated() {
    // Arrange
    InjectExpectationTrace older = buildTrace("Alert", "http://link.com");
    older.setAlertDate(Instant.now().minusSeconds(60));
    older.setMetadata(Map.of("truncated", "true"));
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(buildTrace("Alert", "http://link.com"), older));

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, securityPlatformId, expectationResultSourceType);

    // Assert
    assertEquals(new InjectExpectationTraceCountOutput(1, true), result);
  }

  @Test
  @DisplayName("given a truncated older duplicate should list the flagged copy")
  void given_truncatedOlderDuplicate_should_listTheFlaggedCopy() {
    // Arrange
    InjectExpectationTrace older = buildTrace("Alert", "http://link.com");
    older.setAlertDate(Instant.now().minusSeconds(60));
    older.setMetadata(Map.of("truncated", "true"));
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(buildTrace("Alert", "http://link.com"), older));

    // Act
    List<InjectExpectationTrace> result =
        injectExpectationTraceService.getInjectExpectationTracesFromCollector(
            injectExpectationId, securityPlatformId);

    // Assert
    assertEquals(List.of(older), result);
  }

  @Test
  void getAlertLinksNumber_ZeroCount() {
    // Arrange
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(Collections.emptyList());

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, securityPlatformId, expectationResultSourceType);

    // Assert
    assertEquals(0L, result.count());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
  }

  @Test
  void getAlertLinksNumber_CollectorSource_ResolvesSecurityPlatformFromExternalReference() {
    // Arrange: security-platform results carry the collector id; the service must resolve it
    // to the backing security platform before querying the traces
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    String collectorId = UUID.randomUUID().toString();
    when(securityPlatformRepository.findByExternalReference(collectorId))
        .thenReturn(Optional.of(securityPlatform));
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(injectExpectationTrace));

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, collectorId, "collector");

    // Assert: the trace query receives the resolved security platform id, not the collector id
    assertEquals(1L, result.count());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
  }

  @Test
  void getAlertLinksNumber_AssetLevelExpectation_AggregatesChildAgentExpectations() {
    // Arrange: an asset-level detection expectation (asset set, no agent) whose alerts live on
    // its two child agent expectations of the same type; both agents matched the same physical
    // alert, so the roll-up must count it once
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    DetectionInjectExpectation assetExpectation = buildAssetLevelExpectation(injectExpectationId);
    when(injectExpectationRepository.findById(injectExpectationId))
        .thenReturn(Optional.of(assetExpectation));
    when(injectExpectationRepository.findAllWithAgentsByInjectAndAsset(
            assetExpectation.getInject().getId(),
            assetExpectation.getAsset().getId(),
            assetExpectation.getType()))
        .thenReturn(
            List.of(
                buildAgentLevelExpectation("agent-expectation-1"),
                buildAgentLevelExpectation("agent-expectation-2")));
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(
            List.of(
                buildTrace("Shared Alert", "http://shared-link.com"),
                buildTrace("Shared Alert", "http://shared-link.com"),
                buildTrace("Other Alert", "http://other-link.com")));

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, securityPlatformId, expectationResultSourceType);

    // Assert: the trace query receives the asset expectation id plus both child agent ids,
    // and the per-agent duplicate of the shared alert is counted once
    assertEquals(2L, result.count());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(
            List.of(injectExpectationId, "agent-expectation-1", "agent-expectation-2"),
            securityPlatformId);
  }

  @Test
  void getInjectExpectationTracesFromCollector_AssetLevelExpectation_AggregatesChildAgents() {
    // Arrange
    DetectionInjectExpectation assetExpectation = buildAssetLevelExpectation(injectExpectationId);
    when(injectExpectationRepository.findById(injectExpectationId))
        .thenReturn(Optional.of(assetExpectation));
    when(injectExpectationRepository.findAllWithAgentsByInjectAndAsset(
            assetExpectation.getInject().getId(),
            assetExpectation.getAsset().getId(),
            assetExpectation.getType()))
        .thenReturn(List.of(buildAgentLevelExpectation("agent-expectation-1")));
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(injectExpectationTrace));

    // Act
    List<InjectExpectationTrace> result =
        injectExpectationTraceService.getInjectExpectationTracesFromCollector(
            injectExpectationId, securityPlatformId);

    // Assert: the list query receives the asset expectation id plus the child agent id
    assertEquals(1, result.size());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(
            List.of(injectExpectationId, "agent-expectation-1"), securityPlatformId);
  }

  @Test
  void getAlertLinksNumber_AgentLevelExpectation_ResolvesToItself() {
    // Arrange: an agent-level expectation must never trigger the aggregation lookup
    when(injectExpectationService.isInjectExpectationInScope(injectExpectationId)).thenReturn(true);
    DetectionInjectExpectation agentExpectation = buildAgentLevelExpectation(injectExpectationId);
    when(injectExpectationRepository.findById(injectExpectationId))
        .thenReturn(Optional.of(agentExpectation));
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(injectExpectationTrace));

    // Act
    InjectExpectationTraceCountOutput result =
        injectExpectationTraceService.getAlertLinksNumber(
            injectExpectationId, securityPlatformId, expectationResultSourceType);

    // Assert
    assertEquals(1L, result.count());
    verify(injectExpectationTraceRepository)
        .findByExpectationsAndSecurityPlatform(List.of(injectExpectationId), securityPlatformId);
    verify(injectExpectationRepository, never())
        .findAllWithAgentsByInjectAndAsset(anyString(), anyString(), any());
  }

  @Test
  void getInjectExpectationTracesFromCollector_DuplicateAlerts_KeepsNewestDeterministically() {
    // Arrange: the same physical alert stored on two agent expectations, returned by the DB in
    // arbitrary order (oldest first here since the query has no ORDER BY); the aggregated view
    // must always keep the newest occurrence as the representative
    Instant now = Instant.now();
    InjectExpectationTrace olderTrace = buildTrace("Shared Alert", "http://shared-link.com");
    olderTrace.setAlertDate(now.minusSeconds(3600));
    InjectExpectationTrace newerTrace = buildTrace("Shared Alert", "http://shared-link.com");
    newerTrace.setAlertDate(now);
    when(injectExpectationRepository.findById(injectExpectationId)).thenReturn(Optional.empty());
    when(injectExpectationTraceRepository.findByExpectationsAndSecurityPlatform(
            anyCollection(), anyString()))
        .thenReturn(List.of(olderTrace, newerTrace));

    // Act
    List<InjectExpectationTrace> result =
        injectExpectationTraceService.getInjectExpectationTracesFromCollector(
            injectExpectationId, securityPlatformId);

    // Assert
    assertEquals(1, result.size());
    assertEquals(newerTrace, result.get(0));
  }

  private DetectionInjectExpectation buildAssetLevelExpectation(final String expectationId) {
    Inject inject = new Inject();
    inject.setId(UUID.randomUUID().toString());
    Asset asset = new Asset();
    asset.setId(UUID.randomUUID().toString());
    DetectionInjectExpectation assetExpectation = new DetectionInjectExpectation();
    assetExpectation.setId(expectationId);
    assetExpectation.setInject(inject);
    assetExpectation.setAsset(asset);
    return assetExpectation;
  }

  private DetectionInjectExpectation buildAgentLevelExpectation(final String expectationId) {
    Agent agent = new Agent();
    agent.setId(UUID.randomUUID().toString());
    DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
    agentExpectation.setId(expectationId);
    agentExpectation.setAgent(agent);
    return agentExpectation;
  }

  private InjectExpectationTrace buildTrace(final String alertName, final String alertLink) {
    InjectExpectationTrace trace = new InjectExpectationTrace();
    trace.setId(UUID.randomUUID().toString());
    trace.setSecurityPlatform(securityPlatform);
    trace.setAlertDate(Instant.now());
    trace.setAlertName(alertName);
    trace.setAlertLink(alertLink);
    return trace;
  }

  @Test
  void given_traceWithMetadata_should_insertItAsJson() {
    // Arrange
    InjectExpectationTraceInput input = buildTraceInput();
    input.setMetadata(Map.of("event_id", "01JABC"));

    // Act
    injectExpectationTraceService.bulkInsertInjectExpectationTraces(List.of(input), "any-tenant");

    // Assert
    verify(injectExpectationTraceRepository)
        .insertIfNotExists(
            anyString(),
            eq(injectExpectationId),
            eq(securityPlatformId),
            eq("http://test-link.com"),
            eq("Test Alert"),
            any(),
            isNull(),
            eq("{\"event_id\":\"01JABC\"}"),
            any(),
            any());
  }

  @Test
  void given_traceWithoutMetadata_should_insertNullMetadata() {
    // Arrange
    InjectExpectationTraceInput input = buildTraceInput();

    // Act
    injectExpectationTraceService.bulkInsertInjectExpectationTraces(List.of(input), "any-tenant");

    // Assert
    verify(injectExpectationTraceRepository)
        .insertIfNotExists(
            anyString(),
            eq(injectExpectationId),
            eq(securityPlatformId),
            anyString(),
            anyString(),
            any(),
            isNull(),
            isNull(),
            any(),
            any());
  }

  @Test
  void given_traceWithEmptyMetadata_should_insertNullMetadata() {
    // Arrange
    InjectExpectationTraceInput input = buildTraceInput();
    input.setMetadata(Map.of());

    // Act
    injectExpectationTraceService.bulkInsertInjectExpectationTraces(List.of(input), "any-tenant");

    // Assert
    verify(injectExpectationTraceRepository)
        .insertIfNotExists(
            anyString(),
            eq(injectExpectationId),
            eq(securityPlatformId),
            anyString(),
            anyString(),
            any(),
            isNull(),
            isNull(),
            any(),
            any());
  }

  @Test
  void given_metadataThatCannotBeSerialized_should_throwIllegalArgument() throws Exception {
    // Arrange
    InjectExpectationTraceInput input = buildTraceInput();
    input.setMetadata(Map.of("event_id", "01JABC"));
    doThrow(new JsonProcessingException("boom") {}).when(objectMapper).writeValueAsString(any());

    // Act & Assert
    assertThrows(
        IllegalArgumentException.class,
        () ->
            injectExpectationTraceService.bulkInsertInjectExpectationTraces(
                List.of(input), "any-tenant"));
    verify(injectExpectationTraceRepository, never())
        .insertIfNotExists(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
  }

  private InjectExpectationTraceInput buildTraceInput() {
    Collector collector = new Collector();
    collector.setType("collector-type");
    collector.setSecurityPlatform(securityPlatform);
    when(collectorRepository.findById(any())).thenReturn(Optional.of(collector));
    when(injectExpectationService.findInjectExpectationIdsInScope(any()))
        .thenReturn(Set.of(injectExpectationId));

    InjectExpectationTraceInput input = new InjectExpectationTraceInput();
    input.setInjectExpectationId(injectExpectationId);
    input.setSourceId("collector-id");
    input.setAlertName("Test Alert");
    input.setAlertLink("http://test-link.com");
    input.setAlertDate(Instant.now());
    return input;
  }

  @Test
  void createInjectExpectationTrace_WithNullTrace() {
    // Act & Assert
    injectExpectationTraceService.bulkInsertInjectExpectationTraces(List.of(), "any-tenant");
    verify(collectorRepository, never()).save(any());
    verify(injectExpectationTraceRepository, never()).save(any());
  }
}

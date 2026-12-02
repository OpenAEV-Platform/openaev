package io.openaev.service;

import static io.openaev.collectors.expectations_vulnerability_manager.ExpectationsVulnerabilityManagerCollector.EXPECTATIONS_VULNERABILITY_COLLECTOR_ID;
import static io.openaev.utils.fixtures.InjectExpectationFixture.createVulnerabilityInjectExpectation;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.aop.WorkflowUpdateEventAspect;
import io.openaev.aop.audit_log.AuditEvent;
import io.openaev.aop.audit_log.AuditEventOrigin;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.config.DefaultOpenAEVPrincipal;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.execution.ExecutableInject;
import io.openaev.expectation.ExpectationSignature;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.form.InjectExpectationUpdateFromCollectorInput;
import io.openaev.rest.inject.service.ExecutionProcessingContext;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.chaining.WorkflowUpdateEventPublisher;
import io.openaev.service.expectation.ExpectationBehavior;
import io.openaev.service.expectation.ExpectationBehaviorResolver;
import io.openaev.service.expectation.ExpectationVerdict;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class InjectExpectationServiceTest {

  @Mock private InjectExpectationRepository injectExpectationRepository;
  @Mock private InjectService injectService;
  @Mock private InjectExpectationLockService injectExpectationLockService;
  @Mock private CollectorService collectorService;
  @Mock private InjectorContractContentUtils injectorContractContentUtils;
  @Mock private AuditLogger auditLogger;
  @Mock private ExpectationBehaviorResolver expectationBehaviorResolver;
  @Mock private PreviewFeatureService previewFeatureService;

  // Unstubbed: findByExternalReference defaults to Optional.empty(), so vulnerability verdicts
  // keep the legacy Expectations Vulnerability Manager attribution in these tests.
  @Mock private SecurityPlatformRepository securityPlatformRepository;
  @Mock private ExpectationBehavior<BaseInjectExpectation> behavior;
  @Spy @InjectMocks private InjectExpectationService injectExpectationService;
  @Spy private ObjectMapper mapper = new ObjectMapper();

  private Inject inject;
  private Agent agent;

  private static final String TENANT_ID = "tenant-vulnerability-manager";

  @BeforeEach
  void setUp() {
    agent = AgentFixture.createDefaultAgentService();
    inject = InjectFixture.getDefaultInject();
    inject.setTenant(new Tenant(TENANT_ID));
    inject.setExpectations(List.of(createVulnerabilityInjectExpectation(inject, agent)));
    injectExpectationService.mapper = mapper;
    ReflectionTestUtils.setField(injectExpectationService, "auditLogger", Optional.of(auditLogger));
    Collector vulnerabilityManager =
        CollectorFixture.createDefaultCollector("Expectations Vulnerability Manager");
    vulnerabilityManager.setId(EXPECTATIONS_VULNERABILITY_COLLECTOR_ID);
    lenient()
        .when(collectorService.collector(EXPECTATIONS_VULNERABILITY_COLLECTOR_ID))
        .thenReturn(vulnerabilityManager);
    lenient().when(expectationBehaviorResolver.resolveFor(any())).thenReturn(behavior);
    lenient().doReturn(List.of()).when(behavior).applyResultToLeaves(any(), any());
    lenient().doReturn(List.of()).when(behavior).recomputeParentScores(anyList());
  }

  @org.junit.jupiter.api.AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  /** A verdict written on the leaves of an expectation, and what it concludes for it. */
  private record WrittenVerdict(BaseInjectExpectation expectation, ExpectationVerdict verdict) {

    boolean success() {
      return verdict.score() >= expectation.getExpectedScore();
    }
  }

  private List<WrittenVerdict> writtenVerdicts() {
    ArgumentCaptor<BaseInjectExpectation> expectations =
        ArgumentCaptor.forClass(BaseInjectExpectation.class);
    ArgumentCaptor<ExpectationVerdict> verdicts = ArgumentCaptor.forClass(ExpectationVerdict.class);
    verify(behavior, atLeast(0)).applyResultToLeaves(expectations.capture(), verdicts.capture());
    List<WrittenVerdict> written = new ArrayList<>();
    for (int i = 0; i < expectations.getAllValues().size(); i++) {
      written.add(
          new WrittenVerdict(expectations.getAllValues().get(i), verdicts.getAllValues().get(i)));
    }
    return written;
  }

  private void assertNoVerdictWritten() {
    assertThat(writtenVerdicts()).isEmpty();
  }

  private ExecutionProcessingContext createContext(InjectExecutionInput input) {
    return new ExecutionProcessingContext(inject, agent, input, Map.of());
  }

  private InjectExecutionInput buildDefaultInput(JsonNode structuredOutput) {
    InjectExecutionInput input = new InjectExecutionInput();
    input.setMessage("message");
    input.setOutputStructured(structuredOutput != null ? String.valueOf(structuredOutput) : null);
    input.setOutputRaw("outputRaw");
    input.setStatus(ExecutionTraceStatus.EXECUTED.toString());
    input.setDuration(10);
    input.setAction(InjectExecutionAction.command_execution);
    return input;
  }

  private void setupVulnerabilityExpectation() {
    BaseInjectExpectation expectation = createVulnerabilityInjectExpectation(inject, agent);
    inject.setExpectations(List.of(expectation));
  }

  /** Verifies that a single verdict is written and returns it. */
  private WrittenVerdict captureSingleVerdict() {
    List<WrittenVerdict> written = writtenVerdicts();
    assertThat(written).hasSize(1);
    return written.get(0);
  }

  private static io.openaev.model.inject.form.Expectation createFormExpectation(
      BaseInjectExpectation.EXPECTATION_TYPE type) {
    io.openaev.model.inject.form.Expectation expectation =
        ExpectationFixture.createExpectation(type, "test-" + type.name().toLowerCase());
    expectation.setExpectationGroup(false);
    return expectation;
  }

  private AuditEvent invokeExpectationResultAudit(
      BaseInjectExpectation expectation, InjectExpectationResult sourceResult) throws Exception {
    Method method =
        InjectExpectationService.class.getDeclaredMethod(
            "logExpectationResultEvent",
            BaseInjectExpectation.class,
            InjectExpectationResult.class);
    method.setAccessible(true);
    method.invoke(injectExpectationService, expectation, sourceResult);

    ArgumentCaptor<AuditEvent> auditEventCaptor = ArgumentCaptor.forClass(AuditEvent.class);
    verify(auditLogger).logEvent(auditEventCaptor.capture());
    return auditEventCaptor.getValue();
  }

  @Nested
  @DisplayName("Expectation result audit logging")
  class ExpectationResultAuditLogging {

    @Test
    @DisplayName("Automatic expectation result emits EXPECTATION_RESULT with SYSTEM origin")
    void
        given_automaticExpectationResult_should_emitExpectationResultAuditEvent_withAutomaticSourceAndSystemOrigin()
            throws Exception {
      // Arrange
      BaseInjectExpectation expectation = createVulnerabilityInjectExpectation(inject, agent);
      expectation.setId("expectation-automatic");
      expectation.setExpectedScore(50.0);
      expectation.setScore(75.0);
      InjectExpectationResult sourceResult =
          InjectExpectationResult.builder()
              .sourceId("collector-1")
              .sourceName("EDR Collector")
              .sourceType("automatic")
              .date(Instant.parse("2026-08-05T10:15:30Z"))
              .build();

      // Act
      AuditEvent event = invokeExpectationResultAudit(expectation, sourceResult);

      // Assert
      assertEquals(AuditEventScope.EXPECTATION_RESULT, event.getEventScope());
      assertEquals(AuditEventOrigin.SYSTEM, event.getOrigin());
      assertEquals("automatic", event.getContextData().get("source_type"));
    }

    @Test
    @DisplayName("Manual expectation result emits EXPECTATION_RESULT with REQUEST origin and user")
    void
        given_manualExpectationResult_should_emitExpectationResultAuditEvent_withManualSourceUserAttributionAndRequestOrigin()
            throws Exception {
      // Arrange
      String userId = "user-42";
      DefaultOpenAEVPrincipal principal =
          new DefaultOpenAEVPrincipal(userId, List.of(), false, "en");
      SecurityContextHolder.getContext()
          .setAuthentication(new TestingAuthenticationToken(principal, null));

      BaseInjectExpectation expectation = createVulnerabilityInjectExpectation(inject, agent);
      expectation.setId("expectation-manual");
      expectation.setExpectedScore(50.0);
      expectation.setScore(null);
      InjectExpectationResult sourceResult =
          InjectExpectationResult.builder()
              .sourceId("manual-source")
              .sourceName(userId)
              .sourceType("manual")
              .build();

      // Act
      AuditEvent event = invokeExpectationResultAudit(expectation, sourceResult);

      // Assert
      assertEquals(AuditEventScope.EXPECTATION_RESULT, event.getEventScope());
      assertEquals(AuditEventOrigin.SYSTEM, event.getOrigin());
      assertEquals("manual", event.getContextData().get("source_type"));
      assertEquals(userId, event.getContextData().get("source"));
    }
  }

  @Test
  @DisplayName("Should return early when build input expectations are null or empty")
  void given_nullOrEmptyExpectations_should_notSaveAnyInjectExpectation() {
    // Arrange
    ExecutableInject executableInject = mock(ExecutableInject.class);

    // Act
    injectExpectationService.computeAndSaveExpectations(executableInject, List.of(), "implantType");
    injectExpectationService.computeAndSaveExpectations(executableInject, null, "implantType");

    // Assert
    verify(injectExpectationRepository, never()).saveAll(any());
  }

  @Nested
  @DisplayName("Logging expectation creation behind its preview feature")
  class LoggingCreationFlag {

    private ExecutableInject executableInjectOf(Inject target) {
      ExecutableInject executableInject = mock(ExecutableInject.class);
      Injection injection = mock(Injection.class);
      when(executableInject.getInjection()).thenReturn(injection);
      when(injection.getInject()).thenReturn(target);
      return executableInject;
    }

    @Test
    @DisplayName("given_flag_off_should_skip_logging_expectations")
    void given_flag_off_should_skip_logging_expectations() {
      // Arrange
      ExecutableInject executableInject = executableInjectOf(inject);
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION))
          .thenReturn(false);

      // Act
      injectExpectationService.computeAndSaveExpectations(
          executableInject,
          List.of(createFormExpectation(BaseInjectExpectation.EXPECTATION_TYPE.LOGGING)),
          "implantType");

      // Assert
      verify(expectationBehaviorResolver, never()).resolveForForm(any(), any());
    }

    @Test
    @DisplayName("given_flag_on_should_create_logging_expectations")
    @SuppressWarnings("unchecked")
    void given_flag_on_should_create_logging_expectations() {
      // Arrange
      ExecutableInject executableInject = executableInjectOf(inject);
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION))
          .thenReturn(true);
      ExpectationBehavior<BaseInjectExpectation> behavior = mock(ExpectationBehavior.class);
      when(expectationBehaviorResolver.resolveForForm(any(), any())).thenReturn(behavior);

      // Act
      injectExpectationService.computeAndSaveExpectations(
          executableInject,
          List.of(createFormExpectation(BaseInjectExpectation.EXPECTATION_TYPE.LOGGING)),
          "implantType");

      // Assert
      verify(behavior).initializeAndSaveInjectExpectationsFromExecutableInject(any(), any(), any());
    }

    @Test
    @DisplayName("given_flag_off_should_still_create_other_expectations")
    @SuppressWarnings("unchecked")
    void given_flag_off_should_still_create_other_expectations() {
      // Arrange
      ExecutableInject executableInject = executableInjectOf(inject);
      ExpectationBehavior<BaseInjectExpectation> behavior = mock(ExpectationBehavior.class);
      when(expectationBehaviorResolver.resolveForForm(any(), any())).thenReturn(behavior);

      // Act
      injectExpectationService.computeAndSaveExpectations(
          executableInject,
          List.of(createFormExpectation(BaseInjectExpectation.EXPECTATION_TYPE.DETECTION)),
          "implantType");

      // Assert
      verify(behavior).initializeAndSaveInjectExpectationsFromExecutableInject(any(), any(), any());
      verify(previewFeatureService, never()).isFeatureEnabled(any());
    }
  }

  @Test
  @DisplayName("Content-based creation: a null stored content must not fail and creates nothing")
  void given_injectWithoutContent_should_notFailNorCreateExpectations() throws Exception {
    // An inject without stored content converts to a null BaseInjectContent: the content-based
    // entry point must stay null-safe instead of failing on content.getExpectations().
    inject.setContent(null);
    inject.setInjectorContract(null);

    ExecutableInject executableInject = mock(ExecutableInject.class);
    Injection injection = mock(Injection.class);
    when(executableInject.getInjection()).thenReturn(injection);
    when(injection.getInject()).thenReturn(inject);

    assertDoesNotThrow(
        () -> injectExpectationService.computeAndSaveExpectations(executableInject, "implant"));

    verify(injectExpectationRepository, never()).saveAll(any());
  }

  @Test
  @DisplayName("Agent path: empty structured output concludes not vulnerable")
  void shouldSetNotVulnerableWhenEmptyStructuredOutput() {
    setupVulnerabilityExpectation();

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    assertTrue(captureSingleVerdict().success());
  }

  @Test
  @DisplayName("Agent path: empty CVE array concludes not vulnerable")
  void shouldSetNotVulnerableWhenStructuredOutputIsEmptyArray() {
    // isArray()=true but size()=0 -> not vulnerable
    setupVulnerabilityExpectation();

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createArrayNode());

    assertTrue(captureSingleVerdict().success());
  }

  @Test
  @DisplayName("Agent path: non-empty CVE array concludes vulnerable for the agent's asset")
  void shouldSetVulnerableWhenStructuredOutputIsNonEmptyArray() {
    // isArray()=true and size()>0 -> vulnerable
    ArrayNode structuredOutput = mapper.createArrayNode();
    structuredOutput.addObject().put("id", "CVE-2025-9999");
    setupVulnerabilityExpectation();

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), structuredOutput);

    WrittenVerdict written = captureSingleVerdict();
    assertFalse(written.success());
    assertEquals(EXPECTATIONS_VULNERABILITY_COLLECTOR_ID, written.verdict().sourceId());
  }

  @Test
  @DisplayName(
      "Vulnerability manager verdicts stamp its last execution once per batch, not per expectation")
  void given_vulnerabilityManagerVerdicts_should_stampLastExecutionOncePerBatch() {
    BaseInjectExpectation exp1 = createVulnerabilityInjectExpectation(inject, agent);
    BaseInjectExpectation exp2 = createVulnerabilityInjectExpectation(inject, agent);
    inject.setExpectations(List.of(exp1, exp2));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    verify(collectorService, times(1))
        .updateLastExecution(EXPECTATIONS_VULNERABILITY_COLLECTOR_ID, TENANT_ID);
  }

  @Test
  @DisplayName("No verdict written: the vulnerability manager last execution is not stamped")
  void given_noVulnerabilityExpectation_should_notStampLastExecution() {
    inject.setExpectations(List.of());

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    verify(collectorService, never()).updateLastExecution(any(), any());
  }

  @Test
  @DisplayName("Should do nothing when no vulnerability expectations match the agent")
  void shouldDoNothingWhenNoVulnerabilityExpectationsForAgent() {
    // Expectation belongs to a different agent -> filtered out -> early return
    Agent otherAgent = AgentFixture.createDefaultAgentService();
    BaseInjectExpectation expectationForOtherAgent =
        createVulnerabilityInjectExpectation(inject, otherAgent);
    inject.setExpectations(List.of(expectationForOtherAgent));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    assertNoVerdictWritten();
  }

  @Test
  @DisplayName("Should do nothing when expectations are not of vulnerability type")
  void shouldDoNothingWhenExpectationsAreNotVulnerabilityType() {
    // Only non-VULNERABILITY expectations -> filtered out -> early return
    BaseInjectExpectation prevention =
        InjectExpectationFixture.createPreventionInjectExpectation(inject, null);
    BaseInjectExpectation detection =
        InjectExpectationFixture.createDetectionInjectExpectation(inject, null);
    inject.setExpectations(List.of(prevention, detection));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    assertNoVerdictWritten();
  }

  @Test
  @DisplayName(
      "Should do nothing for an agent execution when the expectation is not bound to an agent")
  void shouldDoNothingWhenExpectationHasNullAgent() {
    // exp.getAgent() == null while ctx.agent() != null -> filtered out -> early return
    BaseInjectExpectation expectationWithNullAgent =
        createVulnerabilityInjectExpectation(inject, null);
    inject.setExpectations(List.of(expectationWithNullAgent));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    assertNoVerdictWritten();
  }

  @Test
  @DisplayName("Should do nothing when inject has no expectations")
  void shouldDoNothingWhenInjectHasNoExpectations() {
    inject.setExpectations(List.of());

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    assertNoVerdictWritten();
  }

  @Test
  @DisplayName("Should call update for each vulnerability expectation")
  void shouldCallUpdateForEachVulnerabilityExpectation() {
    // Two vulnerability expectations for the same agent
    BaseInjectExpectation exp1 = createVulnerabilityInjectExpectation(inject, agent);
    BaseInjectExpectation exp2 = createVulnerabilityInjectExpectation(inject, agent);
    inject.setExpectations(List.of(exp1, exp2));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    // one verdict written per expectation, on the expectation of the inject itself
    assertThat(writtenVerdicts())
        .extracting(WrittenVerdict::expectation)
        .containsExactly(exp1, exp2);
  }

  @Test
  @DisplayName("Verdicts are written on the expectations of the inject, never re-read by id")
  void given_vulnerabilityExpectationsOfTheInject_should_notReadThemAgainById() {
    BaseInjectExpectation exp1 = createVulnerabilityInjectExpectation(inject, agent);
    BaseInjectExpectation exp2 = createVulnerabilityInjectExpectation(inject, agent);
    inject.setExpectations(List.of(exp1, exp2));

    injectExpectationService.matchesVulnerabilityExpectations(
        createContext(buildDefaultInput(null)), mapper.createObjectNode());

    verify(injectExpectationRepository, never()).findByIdOfInjectInScope(any());
  }

  @Nested
  @DisplayName("matchesVulnerabilityExpectations - injector path (agent == null)")
  class MatchesVulnerabilityExpectationsInjectorPath {

    private VulnerabilityInjectExpectation expectationAssetOne;
    private VulnerabilityInjectExpectation expectationAssetTwo;
    private VulnerabilityInjectExpectation expectationGroup;

    @BeforeEach
    void setUpInjectorPath() {
      Asset assetOne = AssetFixture.createDefaultAsset("vulnerable-asset");
      assetOne.setId("asset-1");
      Asset assetTwo = AssetFixture.createDefaultAsset("clean-asset");
      assetTwo.setId("asset-2");
      AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup("group");
      assetGroup.setId("group-1");

      expectationAssetOne = createVulnerabilityInjectExpectation(inject, null);
      expectationAssetOne.setId("exp-asset-1");
      expectationAssetOne.setAsset(assetOne);
      expectationAssetOne.setAssetGroup(assetGroup);

      expectationAssetTwo = createVulnerabilityInjectExpectation(inject, null);
      expectationAssetTwo.setId("exp-asset-2");
      expectationAssetTwo.setAsset(assetTwo);
      expectationAssetTwo.setAssetGroup(assetGroup);

      expectationGroup = createVulnerabilityInjectExpectation(inject, null);
      expectationGroup.setId("exp-group");
      expectationGroup.setAssetGroup(assetGroup);

      inject.setExpectations(List.of(expectationAssetOne, expectationAssetTwo, expectationGroup));
    }

    private ExecutionProcessingContext injectorContext(ArrayNode structuredOutput) {
      return new ExecutionProcessingContext(
          inject, null, buildDefaultInput(structuredOutput), Map.of());
    }

    private WrittenVerdict capturedVerdict(String expectationId) {
      List<WrittenVerdict> written =
          writtenVerdicts().stream()
              .filter(verdict -> expectationId.equals(verdict.expectation().getId()))
              .toList();
      assertThat(written).hasSize(1);
      return written.get(0);
    }

    // The group score is derived from its assets by the behaviors: no source answers it directly
    private void assertGroupNotAnsweredDirectly() {
      assertThat(writtenVerdicts())
          .extracting(verdict -> verdict.expectation().getId())
          .doesNotContain("exp-group");
    }

    @Test
    @DisplayName("Only the asset carrying the CVE is marked vulnerable, siblings stay clean")
    void shouldMarkOnlyAttributedAssetVulnerable() {
      ArrayNode structuredOutput = mapper.createArrayNode();
      ObjectNode cve = structuredOutput.addObject();
      cve.put("id", "CVE-2025-0001").put("host", "https://vulnerable-host").put("severity", "7.5");
      cve.putArray("asset_id").add("asset-1");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-1").success());
      assertEquals(Boolean.TRUE, capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
    }

    @Test
    @DisplayName("All assets stay clean when the CVE is attributed to an untargeted asset")
    void shouldKeepAllAssetsCleanWhenCveAttributedElsewhere() {
      ArrayNode structuredOutput = mapper.createArrayNode();
      ObjectNode cve = structuredOutput.addObject();
      cve.put("id", "CVE-2025-0002").put("host", "https://other-host").put("severity", "5.0");
      cve.putArray("asset_id").add("asset-unrelated");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      assertEquals(Boolean.TRUE, capturedVerdict("exp-asset-1").success());
      assertEquals(Boolean.TRUE, capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
    }

    @Test
    @DisplayName("Host matching attributes the CVE when asset_id is missing")
    void shouldAttributeCveThroughHostFallback() {
      Endpoint endpointOne = EndpointFixture.createEndpoint();
      endpointOne.setId("asset-1");
      when(injectService.getValueTargetedAssetMap(inject))
          .thenReturn(Map.of("vulnerable-host", endpointOne));

      ArrayNode structuredOutput = mapper.createArrayNode();
      structuredOutput
          .addObject()
          .put("id", "CVE-2025-0003")
          .put("host", "https://vulnerable-host:8443/path")
          .put("severity", "9.8");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-1").success());
      assertEquals(Boolean.TRUE, capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
    }

    @Test
    @DisplayName("Findings without any attribution fall back to the legacy blanket verdict")
    void shouldFallBackToBlanketVerdictWithoutAttribution() {
      when(injectService.getValueTargetedAssetMap(inject)).thenReturn(Map.of());

      ArrayNode structuredOutput = mapper.createArrayNode();
      structuredOutput
          .addObject()
          .put("id", "CVE-2025-0004")
          .put("host", "https://unknown-host")
          .put("severity", "6.1");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-1").success());
      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
    }

    @Test
    @DisplayName(
        "Asset verdicts are attributed to the injector's security platform, the group is derived")
    void shouldAttributeVerdictsToInjectorSecurityPlatform() {
      Injector injector = new Injector();
      injector.setType("openaev_nuclei");
      inject.setInjector(injector);
      SecurityPlatform securityPlatform =
          SecurityPlatformFixture.createDefault("Nuclei", "VULNERABILITY_SCANNER");
      securityPlatform.setId("nuclei-platform");
      when(securityPlatformRepository.findByExternalReference("openaev_nuclei"))
          .thenReturn(Optional.of(securityPlatform));

      ArrayNode structuredOutput = mapper.createArrayNode();
      ObjectNode cve = structuredOutput.addObject();
      cve.put("id", "CVE-2025-0008").put("host", "https://vulnerable-host").put("severity", "7.5");
      cve.putArray("asset_id").add("asset-1");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      // Each asset gets its own verdict through the security platform path: the group is never
      // answered directly, it is derived from its assets
      assertFalse(capturedVerdict("exp-asset-1").success());
      assertTrue(capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
      // No verdict falls back to the generic Expectations Vulnerability Manager collector.
      assertThat(writtenVerdicts())
          .extracting(verdict -> verdict.verdict().sourceId())
          .containsOnly(securityPlatform.getId());
    }

    @Test
    @DisplayName(
        "Mixed attribution: an unattributable finding triggers the blanket verdict for all assets")
    void shouldFallBackToBlanketVerdictOnMixedAttribution() {
      when(injectService.getValueTargetedAssetMap(inject)).thenReturn(Map.of());

      ArrayNode structuredOutput = mapper.createArrayNode();
      ObjectNode attributedCve = structuredOutput.addObject();
      attributedCve
          .put("id", "CVE-2025-0006")
          .put("host", "https://vulnerable-host")
          .put("severity", "7.5");
      attributedCve.putArray("asset_id").add("asset-1");
      structuredOutput
          .addObject()
          .put("id", "CVE-2025-0007")
          .put("host", "https://unknown-host")
          .put("severity", "6.1");

      injectExpectationService.matchesVulnerabilityExpectations(
          injectorContext(structuredOutput), structuredOutput);

      // The second finding cannot be attributed to any targeted asset: rather than silently
      // dropping it, every asset falls back to the legacy blanket verdict.
      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-1").success());
      assertEquals(Boolean.FALSE, capturedVerdict("exp-asset-2").success());
      assertGroupNotAnsweredDirectly();
    }
  }

  // ========================================================================
  // findDistinctInjectIdsByInjectExpectationIds Tests
  // ========================================================================
  @Nested
  @DisplayName("findDistinctInjectIdsByInjectExpectationIds")
  class FindDistinctInjectIdsByInjectExpectationIdsTests {

    @Captor private ArgumentCaptor<Set<String>> expectationIdsCaptor;

    private static Stream<Arguments> testCases() {
      String expectationId1 = UUID.randomUUID().toString();
      String expectationId2 = UUID.randomUUID().toString();
      String expectationId3 = UUID.randomUUID().toString();

      String injectId1 = UUID.randomUUID().toString();
      String injectId2 = UUID.randomUUID().toString();

      return Stream.of(
          Arguments.of(
              "multiple expectation IDs returning multiple inject IDs",
              Set.of(expectationId1, expectationId2, expectationId3),
              Set.of(injectId1, injectId2)),
          Arguments.of(
              "multiple expectation IDs returning single inject ID",
              Set.of(expectationId1, expectationId2),
              Set.of(injectId1)),
          Arguments.of("single expectation ID", Set.of(expectationId1), Set.of(injectId1)),
          Arguments.of("empty expectation IDs", Collections.emptySet(), Collections.emptySet()),
          Arguments.of(
              "expectation IDs with no matching injects",
              Set.of(expectationId1, expectationId2),
              Collections.emptySet()));
    }

    @ParameterizedTest(name = "should handle {0}")
    @MethodSource("testCases")
    void shouldReturnDistinctInjectIds(
        String name, Set<String> expectationIds, Set<String> expectedInjectIds) {
      // Prepare
      when(injectExpectationRepository.findDistinctInjectIdsByInjectExpectationIds(expectationIds))
          .thenReturn(expectedInjectIds);

      // Act
      Set<String> result =
          injectExpectationService.findDistinctInjectIdsByInjectExpectationIds(expectationIds);

      // Assert
      verify(injectExpectationRepository)
          .findDistinctInjectIdsByInjectExpectationIds(expectationIdsCaptor.capture());
      assertEquals(expectationIds, expectationIdsCaptor.getValue());
      assertNotNull(result);
      assertEquals(expectedInjectIds.size(), result.size());
      assertEquals(expectedInjectIds, result);
      verifyNoMoreInteractions(injectExpectationRepository);
    }
  }

  @Nested
  @DisplayName("appendExpectationSignatures")
  class AppendExpectationSignaturesTests {

    @Test
    @DisplayName("Returns immediately when signatures are empty")
    void givenEmptySignaturesShouldReturnWithoutSideEffects() {
      assertDoesNotThrow(
          () ->
              injectExpectationService.appendExpectationSignatures(
                  "inject-id",
                  "agent-id",
                  null,
                  BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                  List.of()));

      verifyNoInteractions(injectExpectationRepository);
    }

    @Test
    @DisplayName("Returns without side effects for a non-technical expectation type")
    void givenNonTechnicalExpectationTypeShouldReturnWithoutSideEffects() {
      List<ExpectationSignature> signatures =
          List.of(new ExpectationSignature("signature-type", "signature-value"));

      assertDoesNotThrow(
          () ->
              injectExpectationService.appendExpectationSignatures(
                  "inject-id",
                  "agent-id",
                  null,
                  BaseInjectExpectation.EXPECTATION_TYPE.MANUAL,
                  signatures));

      verifyNoInteractions(injectExpectationRepository);
      verifyNoInteractions(injectExpectationLockService);
    }

    @Test
    @DisplayName("Delegates to lock service for each matching expectation")
    void givenMatchingExpectationsShouldDelegateToLockService() {
      DetectionInjectExpectation first = new DetectionInjectExpectation();
      first.setId("exp-1");
      DetectionInjectExpectation second = new DetectionInjectExpectation();
      second.setId("exp-2");
      when(injectExpectationRepository.findAllByInjectAndAgent("inject-id", "agent-id"))
          .thenReturn(List.of(first, second));

      injectExpectationService.appendExpectationSignatures(
          "inject-id",
          "agent-id",
          null,
          BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
          List.of(new ExpectationSignature("signature-type", "signature-value")));

      verify(injectExpectationLockService, times(2))
          .applySignaturesForExpectationWithLock(anyString(), any());
    }

    @Test
    @DisplayName("Appends logging signatures to the logging expectations of the target only")
    void given_logging_signatures_should_append_them_to_logging_expectations_only() {
      // Arrange
      LoggingInjectExpectation logging = new LoggingInjectExpectation();
      logging.setId("logging-exp");
      DetectionInjectExpectation detection = new DetectionInjectExpectation();
      detection.setId("detection-exp");
      when(injectExpectationRepository.findAllByInjectAndAgent("inject-id", "agent-id"))
          .thenReturn(List.of(logging, detection));

      // Act
      injectExpectationService.appendExpectationSignatures(
          "inject-id",
          "agent-id",
          null,
          BaseInjectExpectation.EXPECTATION_TYPE.LOGGING,
          List.of(new ExpectationSignature("target_ipv4_address", "10.0.0.5")));

      // Assert
      verify(injectExpectationLockService)
          .applySignaturesForExpectationWithLock(eq("logging-exp"), any());
      verify(injectExpectationLockService, never())
          .applySignaturesForExpectationWithLock(eq("detection-exp"), any());
    }
  }

  @Nested
  @DisplayName("findExpectationsByInjectAndTargetAndTargetType for assets")
  class AssetSecurityPlatformEnrichmentTests {

    @Test
    @DisplayName("Asset expectations mirror their agents' security-platform results")
    void assetExpectationsAreEnrichedWithAgentSecurityPlatformResults() {
      DetectionInjectExpectation assetExpectation = new DetectionInjectExpectation();
      assetExpectation.setId("asset-expectation");
      DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
      agentExpectation.setId("agent-expectation");
      InjectExpectationResult collectorResult =
          InjectExpectationResult.builder()
              .sourceId("collector-1")
              .sourceType("collector")
              .sourceName("EDR Collector")
              .result("Success")
              .build();
      agentExpectation.setResults(new ArrayList<>(List.of(collectorResult)));
      when(injectExpectationRepository.findAllByInjectAndAsset("inject-id", "asset-id"))
          .thenReturn(List.of(assetExpectation));
      when(injectExpectationRepository.findAllAgentExpectationsByInjectAndAsset(
              "inject-id", "asset-id"))
          .thenReturn(List.of(agentExpectation));

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "asset-id", "ASSETS");

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(collectorResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
      // The enrichment must stay display-only: the persistent entity is untouched.
      assertTrue(assetExpectation.getResults().isEmpty());
    }

    @Test
    @DisplayName("Asset view keeps the asset expectation id")
    void given_agentSecurityPlatformResult_should_keepAssetExpectationId() {
      // Arrange
      DetectionInjectExpectation assetExpectation = new DetectionInjectExpectation();
      assetExpectation.setId("asset-expectation");
      DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
      agentExpectation.setId("agent-expectation");
      agentExpectation.setResults(
          new ArrayList<>(
              List.of(
                  InjectExpectationResult.builder()
                      .sourceId("collector-1")
                      .sourceType("collector")
                      .sourceName("EDR Collector")
                      .result("Success")
                      .build())));
      when(injectExpectationRepository.findAllByInjectAndAsset("inject-id", "asset-id"))
          .thenReturn(List.of(assetExpectation));
      when(injectExpectationRepository.findAllAgentExpectationsByInjectAndAsset(
              "inject-id", "asset-id"))
          .thenReturn(List.of(agentExpectation));

      // Act
      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "asset-id", "ASSETS");

      // Assert
      assertEquals(1, merged.size());
      assertNotSame(assetExpectation, merged.get(0));
      assertEquals("asset-expectation", merged.get(0).getId());
    }

    @Test
    @DisplayName(
        "Vulnerability display merge drops the expiration manager row when a platform answered")
    void vulnerabilityDisplayMergeDropsExpirationManagerRowWhenPlatformAnswered() {
      // Regression: the asset target-results view unions the agent children's collector results
      // onto the asset expectation. The agents legitimately expire to the vulnerability default
      // "Not vulnerable" (an agentless scanner never fills them), so the union displayed a
      // redundant - or contradictory - "Expectations Expiration Manager" row next to the genuine
      // scan verdict persisted on the asset row.
      VulnerabilityInjectExpectation assetExpectation = new VulnerabilityInjectExpectation();
      assetExpectation.setId("asset-expectation");
      InjectExpectationResult nucleiResult =
          InjectExpectationResult.builder()
              .sourceId("nuclei-security-platform")
              .sourceType("security-platform")
              .sourceName("Nuclei")
              .result("Not vulnerable")
              .score(100.0)
              .build();
      assetExpectation.setResults(new ArrayList<>(List.of(nucleiResult)));
      VulnerabilityInjectExpectation agentExpectation = new VulnerabilityInjectExpectation();
      agentExpectation.setId("agent-expectation");
      InjectExpectationResult managerResult =
          InjectExpectationResult.builder()
              .sourceId(ExpectationsExpirationManagerConfig.COLLECTOR_ID)
              .sourceType("collector")
              .sourceName("Expectations Expiration Manager")
              .result("Not vulnerable")
              .score(100.0)
              .build();
      agentExpectation.setResults(new ArrayList<>(List.of(managerResult)));
      when(injectExpectationRepository.findAllByInjectAndAsset("inject-id", "asset-id"))
          .thenReturn(List.of(assetExpectation));
      when(injectExpectationRepository.findAllAgentExpectationsByInjectAndAsset(
              "inject-id", "asset-id"))
          .thenReturn(List.of(agentExpectation));

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "asset-id", "ASSETS");

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(nucleiResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName(
        "Vulnerability display merge keeps the expiration manager row when nothing answered")
    void vulnerabilityDisplayMergeKeepsExpirationManagerRowWhenNothingAnswered() {
      // When no platform ever answered, the expiration manager row IS the verdict
      // ("Not vulnerable" by silence) and must stay visible on the asset view.
      VulnerabilityInjectExpectation assetExpectation = new VulnerabilityInjectExpectation();
      assetExpectation.setId("asset-expectation");
      VulnerabilityInjectExpectation agentExpectation = new VulnerabilityInjectExpectation();
      agentExpectation.setId("agent-expectation");
      InjectExpectationResult managerResult =
          InjectExpectationResult.builder()
              .sourceId(ExpectationsExpirationManagerConfig.COLLECTOR_ID)
              .sourceType("collector")
              .sourceName("Expectations Expiration Manager")
              .result("Not vulnerable")
              .score(100.0)
              .build();
      agentExpectation.setResults(new ArrayList<>(List.of(managerResult)));
      when(injectExpectationRepository.findAllByInjectAndAsset("inject-id", "asset-id"))
          .thenReturn(List.of(assetExpectation));
      when(injectExpectationRepository.findAllAgentExpectationsByInjectAndAsset(
              "inject-id", "asset-id"))
          .thenReturn(List.of(agentExpectation));

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "asset-id", "ASSETS");

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(managerResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName("Agentless assets keep their own expectation results unchanged")
    void agentlessAssetExpectationsAreReturnedUnchanged() {
      DetectionInjectExpectation assetExpectation = new DetectionInjectExpectation();
      assetExpectation.setId("asset-expectation");
      when(injectExpectationRepository.findAllByInjectAndAsset("inject-id", "asset-id"))
          .thenReturn(List.of(assetExpectation));
      when(injectExpectationRepository.findAllAgentExpectationsByInjectAndAsset(
              "inject-id", "asset-id"))
          .thenReturn(List.of());

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "asset-id", "ASSETS");

      assertEquals(List.of(assetExpectation), merged);
    }
  }

  @Nested
  @DisplayName("findMergedExpectationsByInjectAndTargetAndTargetType same-type display merge")
  class SameTypeDisplayMergeTests {

    private ManualInjectExpectation manualStep(String id, String name, Double score) {
      ManualInjectExpectation expectation = new ManualInjectExpectation();
      expectation.setId(id);
      expectation.setName(name);
      expectation.setScore(score);
      expectation.setExpectedScore(100.0);
      expectation.setResults(
          new ArrayList<>(
              List.of(
                  InjectExpectationResult.builder()
                      .sourceId("phishing-injector")
                      .sourceType("injector")
                      .sourceName("Phishing")
                      .result(score != null && score == 0.0 ? "Compromised" : "No interaction")
                      .score(score)
                      .build())));
      return expectation;
    }

    @Test
    @DisplayName("Merging same-type expectations never mutates the managed entities")
    void sameTypeMergeIsDisplayOnly() {
      // Regression: the three phishing steps are all MANUAL, so the display merge fires. It used
      // to append the sibling rows' results into the FIRST managed entity and overwrite its score
      // with the max - Hibernate then flushed that on commit, so every poll of the results page
      // grew the row's results JSON (until requests exceeded the Hikari leak threshold and
      // exhausted the pool) and flipped a compromised step back to green in the database.
      ManualInjectExpectation opened = manualStep("exp-opened", "Email not opened", 0.0);
      ManualInjectExpectation clicked = manualStep("exp-clicked", "Link not clicked", 100.0);
      ManualInjectExpectation submitted =
          manualStep("exp-submitted", "Credentials not submitted", 100.0);
      when(injectExpectationRepository.findAllByInjectAndTeam("inject-id", "team-id"))
          .thenReturn(List.of(opened, clicked, submitted));

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findMergedExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "team-id", "TEAMS");

      assertEquals(1, merged.size());
      BaseInjectExpectation electedClone = merged.get(0);
      assertNotSame(opened, electedClone);
      assertEquals(3, electedClone.getResults().size());
      // Worst-step verdict: one compromised step keeps the merged human response red.
      assertEquals(0.0, electedClone.getScore());
      // The managed entities are untouched: nothing to flush back to the database.
      assertEquals(1, opened.getResults().size());
      assertEquals(0.0, opened.getScore());
      assertEquals(1, clicked.getResults().size());
      assertEquals(100.0, clicked.getScore());
      assertEquals(1, submitted.getResults().size());
      assertEquals(100.0, submitted.getScore());
    }

    @Test
    @DisplayName("Merged view keeps the elected expectation id")
    void given_sameTypeExpectations_should_keepElectedExpectationId() {
      // Arrange
      ManualInjectExpectation opened = manualStep("exp-opened", "Email not opened", 0.0);
      ManualInjectExpectation clicked = manualStep("exp-clicked", "Link not clicked", 100.0);
      when(injectExpectationRepository.findAllByInjectAndTeam("inject-id", "team-id"))
          .thenReturn(List.of(opened, clicked));

      // Act
      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findMergedExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "team-id", "TEAMS");

      // Assert
      assertEquals(1, merged.size());
      assertNotSame(opened, merged.get(0));
      assertEquals("exp-opened", merged.get(0).getId());
    }

    @Test
    @DisplayName("A single expectation per type is returned as-is")
    void singleExpectationPerTypeIsReturnedAsIs() {
      ManualInjectExpectation single = manualStep("exp-single", "Manual validation", null);
      when(injectExpectationRepository.findAllByInjectAndTeam("inject-id", "team-id"))
          .thenReturn(List.of(single));

      List<? extends BaseInjectExpectation> merged =
          injectExpectationService.findMergedExpectationsByInjectAndTargetAndTargetType(
              "inject-id", "team-id", "TEAMS");

      assertEquals(List.of(single), merged);
    }
  }

  @Nested
  @DisplayName("findExpectationsByInjectAndTargetAndTargetType for asset groups")
  class AssetGroupSecurityPlatformEnrichmentTests {

    private InjectExpectationResult collectorResult(String result, Double score) {
      return InjectExpectationResult.builder()
          .sourceId("collector-1")
          .sourceType("collector")
          .sourceName("Microsoft Defender")
          .result(result)
          .score(score)
          .build();
    }

    private List<? extends BaseInjectExpectation> merge() {
      return injectExpectationService.findExpectationsByInjectAndTargetAndTargetType(
          "inject-id", "group-id", "ASSETS_GROUPS");
    }

    @Test
    @DisplayName("Asset-group expectations mirror their children's security-platform results")
    void assetGroupExpectationsAreEnrichedWithChildrenSecurityPlatformResults() {
      // Regression (second half of #7147): the collector path writes its per-platform results on
      // the agent rows only, so the group synthesis row displayed NO security platform at all
      // while every underlying asset showed e.g. "Microsoft Defender - Not Prevented".
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
      agentExpectation.setId("agent-expectation");
      InjectExpectationResult defenderResult = collectorResult("Not Detected", 0.0);
      agentExpectation.setResults(new ArrayList<>(List.of(defenderResult)));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(agentExpectation));

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(defenderResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
      // The enrichment must stay display-only: the persistent entity is untouched.
      assertTrue(groupExpectation.getResults().isEmpty());
    }

    @Test
    @DisplayName("Asset-group view keeps the group expectation id")
    void given_childSecurityPlatformResult_should_keepGroupExpectationId() {
      // Arrange
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
      agentExpectation.setId("agent-expectation");
      agentExpectation.setResults(new ArrayList<>(List.of(collectorResult("Not Detected", 0.0))));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(agentExpectation));

      // Act
      List<? extends BaseInjectExpectation> merged = merge();

      // Assert
      assertEquals(1, merged.size());
      assertNotSame(groupExpectation, merged.get(0));
      assertEquals("group-expectation", merged.get(0).getId());
    }

    @Test
    @DisplayName("A platform's group row keeps its worst verdict under the default all-assets rule")
    void assetGroupPlatformRowKeepsWorstVerdictUnderAllAssetsRule() {
      // Default validation rule ("all assets must validate"): one missed asset fails the group,
      // so the platform's overall verdict is its worst result across the group's children.
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      groupExpectation.setExpectationGroup(false);
      groupExpectation.setExpectedScore(100.0);
      DetectionInjectExpectation detectedChild = new DetectionInjectExpectation();
      detectedChild.setId("agent-detected");
      detectedChild.setResults(new ArrayList<>(List.of(collectorResult("Detected", 100.0))));
      DetectionInjectExpectation missedChild = new DetectionInjectExpectation();
      missedChild.setId("agent-missed");
      InjectExpectationResult missedResult = collectorResult("Not Detected", 0.0);
      missedChild.setResults(new ArrayList<>(List.of(missedResult)));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(detectedChild, missedChild));

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(missedResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName("A platform's group row keeps its best verdict under the at-least-one rule")
    void assetGroupPlatformRowKeepsBestVerdictUnderAtLeastOneRule() {
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      groupExpectation.setExpectationGroup(true);
      groupExpectation.setExpectedScore(100.0);
      DetectionInjectExpectation detectedChild = new DetectionInjectExpectation();
      detectedChild.setId("agent-detected");
      InjectExpectationResult detectedResult = collectorResult("Detected", 100.0);
      detectedChild.setResults(new ArrayList<>(List.of(detectedResult)));
      DetectionInjectExpectation missedChild = new DetectionInjectExpectation();
      missedChild.setId("agent-missed");
      missedChild.setResults(new ArrayList<>(List.of(collectorResult("Not Detected", 0.0))));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(detectedChild, missedChild));

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(detectedResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName("An answered child result beats a pending one for the same platform")
    void answeredChildResultBeatsPendingOne() {
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      groupExpectation.setExpectationGroup(false);
      DetectionInjectExpectation pendingChild = new DetectionInjectExpectation();
      pendingChild.setId("agent-pending");
      pendingChild.setResults(new ArrayList<>(List.of(collectorResult(null, null))));
      DetectionInjectExpectation answeredChild = new DetectionInjectExpectation();
      answeredChild.setId("agent-answered");
      InjectExpectationResult answeredResult = collectorResult("Not Detected", 0.0);
      answeredChild.setResults(new ArrayList<>(List.of(answeredResult)));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(pendingChild, answeredChild));

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(answeredResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName("A direct result persisted on the group row itself stays visible")
    void directGroupResultStaysVisible() {
      // Legacy data: assessment injectors (e.g. Nuclei) used to write their verdict directly on the
      // group row (verdicts now land on the leaves): the display union must keep it next to the
      // children's platforms.
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      InjectExpectationResult directResult =
          InjectExpectationResult.builder()
              .sourceId("nuclei-security-platform")
              .sourceType("security-platform")
              .sourceName("Nuclei")
              .result("Detected")
              .score(100.0)
              .build();
      groupExpectation.setResults(new ArrayList<>(List.of(directResult)));
      DetectionInjectExpectation agentExpectation = new DetectionInjectExpectation();
      agentExpectation.setId("agent-expectation");
      InjectExpectationResult defenderResult = collectorResult("Not Detected", 0.0);
      agentExpectation.setResults(new ArrayList<>(List.of(defenderResult)));
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of(agentExpectation));

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(1, merged.size());
      assertThat(merged.get(0).getResults())
          .allSatisfy(
              result ->
                  assertThat(
                          Stream.of(defenderResult, directResult)
                              .anyMatch(expected -> expected.valueEquals(result)))
                      .isTrue());
    }

    @Test
    @DisplayName("Asset groups without children rows are returned unchanged")
    void assetGroupsWithoutChildrenAreReturnedUnchanged() {
      DetectionInjectExpectation groupExpectation = new DetectionInjectExpectation();
      groupExpectation.setId("group-expectation");
      when(injectExpectationRepository.findAllByInjectAndAssetGroup("inject-id", "group-id"))
          .thenReturn(List.of(groupExpectation));
      when(injectExpectationRepository.findAllChildExpectationsByInjectAndAssetGroup(
              "inject-id", "group-id"))
          .thenReturn(List.of());

      List<? extends BaseInjectExpectation> merged = merge();

      assertEquals(List.of(groupExpectation), merged);
    }
  }

  @Nested
  @DisplayName("Vulnerability verdicts notify the chaining engine")
  class VulnerabilityVerdictWorkflowUpdateEvent {

    @Mock private WorkflowUpdateEventPublisher workflowUpdateEventPublisher;

    private InjectExpectationService proxiedService;

    @BeforeEach
    void setUpProxy() {
      // The Spring bean is a proxy carrying the WorkflowUpdateEventAspect: rebuild that proxy
      // around the service under test so the aspect runs as it does at runtime
      AspectJProxyFactory factory = new AspectJProxyFactory(injectExpectationService);
      factory.setProxyTargetClass(true);
      factory.addAspect(new WorkflowUpdateEventAspect(workflowUpdateEventPublisher));
      proxiedService = factory.getProxy();

      inject.setId("vulnerability-inject-id");
    }

    @Test
    @DisplayName(
        "given a vulnerability verdict from an implant output, should notify the step running the"
            + " inject")
    void given_vulnerabilityVerdictFromImplantOutput_should_notifyStepRunningInject() {
      // Arrange
      BaseInjectExpectation expectation = createVulnerabilityInjectExpectation(inject, agent);
      expectation.setId("vulnerability-expectation-id");
      inject.setExpectations(List.of(expectation));

      // Act
      proxiedService.matchesVulnerabilityExpectations(
          createContext(buildDefaultInput(null)), mapper.createArrayNode());

      // Assert
      assertThat(writtenVerdicts())
          .extracting(WrittenVerdict::expectation)
          .containsExactly(expectation);
      verify(workflowUpdateEventPublisher).publishForInject(inject.getId());
    }

    @Test
    @DisplayName(
        "given a vulnerability verdict from an injector output, should notify the step running the"
            + " inject")
    void given_vulnerabilityVerdictFromInjectorOutput_should_notifyStepRunningInject() {
      // Arrange: an assessment injector (Nuclei) scanning one asset, its verdict attributed to the
      // injector's security platform
      Injector injector = new Injector();
      injector.setType("openaev_nuclei");
      inject.setInjector(injector);
      SecurityPlatform securityPlatform =
          SecurityPlatformFixture.createDefault("Nuclei", "VULNERABILITY_SCANNER");
      securityPlatform.setId("nuclei-platform");
      when(securityPlatformRepository.findByExternalReference("openaev_nuclei"))
          .thenReturn(Optional.of(securityPlatform));

      Asset asset = AssetFixture.createDefaultAsset("vulnerable-asset");
      asset.setId("asset-1");
      VulnerabilityInjectExpectation expectation =
          createVulnerabilityInjectExpectation(inject, null);
      expectation.setId("exp-asset-1");
      expectation.setAsset(asset);
      inject.setExpectations(List.of(expectation));

      ArrayNode structuredOutput = mapper.createArrayNode();
      ObjectNode cve = structuredOutput.addObject();
      cve.put("id", "CVE-2021-41773").put("host", "https://vulnerable-host").put("severity", "7.5");
      cve.putArray("asset_id").add("asset-1");

      // Act
      proxiedService.matchesVulnerabilityExpectations(
          new ExecutionProcessingContext(
              inject, null, buildDefaultInput(structuredOutput), Map.of()),
          structuredOutput);

      // Assert
      WrittenVerdict written = captureSingleVerdict();
      assertEquals(expectation, written.expectation());
      assertEquals(securityPlatform.getId(), written.verdict().sourceId());
      assertFalse(written.success());
      verify(workflowUpdateEventPublisher).publishForInject(inject.getId());
    }
  }

  @Nested
  @DisplayName("Agent hijacking expectation behind its preview feature")
  class AgentHijackingFlag {

    private ExecutableInject executableInjectOf(Inject target) {
      ExecutableInject executableInject = mock(ExecutableInject.class);
      Injection injection = mock(Injection.class);
      when(executableInject.getInjection()).thenReturn(injection);
      when(injection.getInject()).thenReturn(target);
      return executableInject;
    }

    @ParameterizedTest(name = "flag enabled: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given_flag_state_should_gate_agent_hijacking_creation")
    @SuppressWarnings("unchecked")
    void given_flag_state_should_gate_agent_hijacking_creation(boolean enabled) {
      // Arrange
      ExecutableInject executableInject = executableInjectOf(inject);
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.AGENT_HIJACKING_EXPECTATION))
          .thenReturn(enabled);
      ExpectationBehavior<BaseInjectExpectation> formBehavior = mock(ExpectationBehavior.class);
      if (enabled) {
        when(expectationBehaviorResolver.resolveForForm(any(), any())).thenReturn(formBehavior);
      }

      // Act
      injectExpectationService.computeAndSaveExpectations(
          executableInject,
          List.of(createFormExpectation(BaseInjectExpectation.EXPECTATION_TYPE.AGENT_HIJACKING)),
          "implantType");

      // Assert
      verify(formBehavior, times(enabled ? 1 : 0))
          .initializeAndSaveInjectExpectationsFromExecutableInject(any(), any(), any());
    }

    @Test
    @DisplayName("given_flag_off_should_refuse_collector_verdict_on_agent_hijacking")
    void given_flag_off_should_refuse_collector_verdict_on_agent_hijacking() {
      // Arrange
      AgentHijackingInjectExpectation expectation = new AgentHijackingInjectExpectation();
      expectation.setId("agent-hijacking-expectation");
      when(injectExpectationRepository.findByIdOfInjectInScope(expectation.getId()))
          .thenReturn(Optional.of(expectation));
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.AGENT_HIJACKING_EXPECTATION))
          .thenReturn(false);
      InjectExpectationUpdateFromCollectorInput input =
          InjectExpectationUpdateFromCollectorInput.builder()
              .collectorId("collector")
              .isSuccess(false)
              .build();

      // Act & Assert
      assertThrows(
          IllegalArgumentException.class,
          () ->
              injectExpectationService.updateInjectExpectationFromCollector(
                  expectation.getId(), input));
    }

    @Test
    @DisplayName("given_team_and_player_expectations_should_feed_only_players")
    void given_team_and_player_expectations_should_feed_only_players() {
      // Arrange
      AgentHijackingInjectExpectation teamExpectation = new AgentHijackingInjectExpectation();
      teamExpectation.setTeam(TeamFixture.getDefaultTeam());
      AgentHijackingInjectExpectation playerExpectation = new AgentHijackingInjectExpectation();
      playerExpectation.setTeam(teamExpectation.getTeam());
      playerExpectation.setUser(UserFixture.getUser());
      when(injectExpectationRepository.findExpectationsNotFilledForSource(
              eq("tenant"),
              eq(BaseInjectExpectation.EXPECTATION_TYPE.AGENT_HIJACKING.name()),
              eq("collector"),
              anyInt()))
          .thenReturn(List.of(teamExpectation, playerExpectation));

      // Act
      List<BaseInjectExpectation> feed =
          injectExpectationService.agentHijackingExpectationsNotFill("tenant", "collector");

      // Assert
      assertThat(feed).containsExactly(playerExpectation);
    }
  }
}

package io.openaev.rest.inject;

import static io.openaev.database.model.InjectorContract.CONTRACT_CONTENT_FIELDS;
import static io.openaev.output_processor.CVEOutputProcessor.ASSET_ID;
import static io.openaev.output_processor.CVEOutputProcessor.HOST;
import static io.openaev.output_processor.CVEOutputProcessor.ID;
import static io.openaev.output_processor.CVEOutputProcessor.SEVERITY;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.FindingRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.injector_contract.outputs.InjectorContractContentOutputElement;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionCallback;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.service.InjectExecutionCallbackService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.queue.BatchQueueService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.FindingFixture;
import io.openaev.utils.fixtures.FindingLocationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.FindingLocationComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.helpers.MarkingClearanceTestHelper;
import io.openaev.utils.helpers.MarkingClearanceTestHelper.MarkedAssets;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * What an injector reports through the execution callback lands on the assets the person who
 * launched the inject may see: a finding on an asset outside that person's clearance is recorded
 * with the unknown location, and neither a re-test nor a later run of the same scan settles a
 * finding on it. The trace names the targets the injector reported, and a member reads it only when
 * cleared for each of them. The injector calls with the catalog connector token, whose clearance
 * covers every marking of the tenant.
 *
 * <p>Deliberately NOT {@code @Transactional}: the findings are recorded in a transaction of their
 * own, which reads only committed assets and injects, and a bearer token request loads its caller
 * in its own scope. Rows are committed in a fresh tenant and the tenant is deleted after each test;
 * the accounts, which belong to no tenant, are deleted first.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WithMockUser
@DisplayName("Injector results and the clearance of the inject's launcher")
class InjectorCallbackLauncherClearanceTest extends IntegrationTest {

  private static final String GREEN_FINDING = "finding-green";
  private static final String RED_FINDING = "finding-red";
  private static final String OUTPUT_FIELD = "detections";
  private static final String TRACE_MESSAGE = "scan of the targets";
  private static final String UNKNOWN_LOCATION = "unknown";
  private static final String PORT_FIELD = "port";
  private static final String SERVICE_FIELD = "service";
  private static final String PORT = "443";
  private static final String SERVICE = "https";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private MarkingClearanceTestHelper clearanceHelper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private UserRepository userRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private FindingRepository findingRepository;
  @Autowired private InjectExecutionCallbackService injectExecutionCallbackService;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private FindingComposer findingComposer;
  @Autowired private FindingLocationComposer findingLocationComposer;
  // A mock, not a spy: isFeatureEnabled is @Cacheable, so a spy's stub goes through the cache
  @MockitoBean private PreviewFeatureService previewFeatureService;

  private String tenantId;
  private String connectorToken;
  private final String greenReaderToken = UUID.randomUUID().toString();
  private User greenReader;
  private Endpoint greenAsset;
  private Endpoint redAsset;
  private MarkingDefinition redMarking;
  private Map<String, User> launchers;
  private BatchQueueService<InjectExecutionCallback> savedQueueService;

  @BeforeEach
  void seed() throws Exception {
    when(previewFeatureService.isFeatureEnabled(any()))
        .thenAnswer(call -> call.getArgument(0) == PreviewFeature.MARKING);
    // The callback is processed in the request, not through the trace queue
    savedQueueService = injectExecutionCallbackService.getInjectTraceQueueService();
    injectExecutionCallbackService.setInjectTraceQueueService(null);
    injectorContractComposer.reset();
    injectStatusComposer.reset();
    injectComposer.reset();
    findingComposer.reset();
    findingLocationComposer.reset();
    tenantId = clearanceHelper.createTenant("injector-clearance");
    launchers =
        clearanceHelper.inTenant(
            tenantId,
            () -> {
              MarkedAssets assets = clearanceHelper.markedAssets(tenantId);
              greenAsset = assets.greenAsset();
              redAsset = assets.redAsset();
              redMarking = assets.red();
              Set<MarkingDefinition> green = Set.of(assets.green());
              Set<MarkingDefinition> greenAndRed = Set.of(assets.green(), assets.red());
              greenReader =
                  clearanceHelper.memberWithToken(
                      tenantId, green, Set.of(Capability.BYPASS), greenReaderToken);
              return Map.of(
                  "clearedGreen",
                  clearanceHelper.member(tenantId, green, Set.of(Capability.ACCESS_ASSETS)),
                  "allRightsClearedGreen",
                  clearanceHelper.member(tenantId, green, Set.of(Capability.BYPASS)),
                  "clearedRed",
                  clearanceHelper.member(tenantId, greenAndRed, Set.of(Capability.ACCESS_ASSETS)),
                  "firstAdmin",
                  userRepository.findById(User.ADMIN_UUID).orElseThrow());
            });
    connectorToken = clearanceHelper.connectorToken(tenantId);
    tenantHelper.attachUserToTenant(greenReader.getId(), tenantId);
  }

  @AfterEach
  void cleanup() {
    injectExecutionCallbackService.setInjectTraceQueueService(savedQueueService);
    clearanceHelper.deleteTenant(
        tenantId,
        Stream.concat(Stream.of(greenReader), launchers.values().stream())
            .filter(user -> !User.ADMIN_UUID.equals(user.getId()))
            .toList());
  }

  @Nested
  @DisplayName("Launcher not cleared for the red asset")
  class LauncherNotCleared {

    static Stream<Arguments> launchers() {
      return Stream.of(
          Arguments.of("clearedGreen", true),
          Arguments.of("allRightsClearedGreen", true),
          Arguments.of("noLauncher", false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("launchers")
    @DisplayName("given a result naming the red asset, should write nothing on the red asset")
    void given_resultNamingTheRedAsset_should_writeNothingOnTheRedAsset(
        String launcher, boolean seesGreen) throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get(launcher), 2);

      // Act
      report(inject, greenAsset, redAsset);

      // Assert
      String greenLocation = seesGreen ? greenAsset.getId() : UNKNOWN_LOCATION;
      assertSoftly(
          softly -> {
            softly
                .assertThat(findingLocationsOf(inject))
                .as("finding locations, read in the tenant at every marking")
                .isEqualTo(Map.of(GREEN_FINDING, greenLocation, RED_FINDING, UNKNOWN_LOCATION));
            softly
                .assertThat(traceTargetsOf(inject))
                .as("targets of the reported trace")
                .isEqualTo(List.of(List.of(greenAsset.getId(), redAsset.getId())));
          });
    }
  }

  @Nested
  @DisplayName("Launcher who may see the red asset")
  class LauncherCleared {

    static Stream<Arguments> launchers() {
      return Stream.of(
          Arguments.of("clearedRed", true),
          Arguments.of("firstAdmin", true),
          Arguments.of("clearedGreen", false));
    }

    @ParameterizedTest(name = "{0}, marking feature on: {1}")
    @MethodSource("launchers")
    @DisplayName("given a result naming the red asset, should write it on the red asset")
    void given_resultNamingTheRedAsset_should_writeItOnTheRedAsset(
        String launcher, boolean markingFeatureOn) throws Exception {
      // Arrange
      when(previewFeatureService.isFeatureEnabled(any()))
          .thenAnswer(call -> markingFeatureOn && call.getArgument(0) == PreviewFeature.MARKING);
      Inject inject = pendingInjectLaunchedBy(launchers.get(launcher), 2);

      // Act
      report(inject, greenAsset, redAsset);

      // Assert
      assertThat(findingLocationsOf(inject))
          .isEqualTo(Map.of(GREEN_FINDING, greenAsset.getId(), RED_FINDING, redAsset.getId()));
      assertThat(traceTargetsOf(inject))
          .isEqualTo(List.of(List.of(greenAsset.getId(), redAsset.getId())));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(SettlingRun.class)
    @DisplayName(
        "given a value detected on the green asset, should settle the finding of that value on the"
            + " red asset")
    void given_valueDetectedOnTheGreenAsset_should_settleTheFindingOfThatValueOnTheRedAsset(
        SettlingRun run) throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get("clearedRed"), 2, run.output);
      String findingId = findingSettledBy(run, inject, redAsset, detectedValue(run, greenAsset));

      // Act
      report(inject, greenAsset, redAsset);

      // Assert
      assertThat(statusesOf(inject, findingId))
          .isEqualTo(new Statuses(ExecutionStatus.EXECUTED, FindingStatus.NOT_REPRODUCED));
    }
  }

  @Nested
  @DisplayName("Settlement by a run launched by a member cleared for green only")
  class Settlement {

    @ParameterizedTest(name = "{0}")
    @EnumSource(SettlingRun.class)
    @DisplayName("given a finding on the red asset, should leave the finding open")
    void given_findingOnTheRedAsset_should_leaveTheFindingOpen(SettlingRun run) throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get("clearedGreen"), 1, run.output);
      String findingId = findingSettledBy(run, inject, redAsset);

      // Act
      report(inject, redAsset);

      // Assert
      assertThat(statusesOf(inject, findingId))
          .isEqualTo(new Statuses(ExecutionStatus.EXECUTED, FindingStatus.OPEN));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(SettlingRun.class)
    @DisplayName("given a finding on the green asset, should settle it not reproduced")
    void given_findingOnTheGreenAsset_should_settleItNotReproduced(SettlingRun run)
        throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get("clearedGreen"), 1, run.output);
      String findingId = findingSettledBy(run, inject, greenAsset);

      // Act
      report(inject, greenAsset);

      // Assert
      assertThat(statusesOf(inject, findingId))
          .isEqualTo(new Statuses(ExecutionStatus.EXECUTED, FindingStatus.NOT_REPRODUCED));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(SettlingRun.class)
    @DisplayName(
        "given the red asset granted between two results, should leave the finding detected on it"
            + " open")
    void given_redAssetGrantedBetweenTwoResults_should_leaveTheFindingDetectedOnItOpen(
        SettlingRun run) throws Exception {
      // Arrange
      User launcher = launchers.get("clearedGreen");
      Inject inject = pendingInjectLaunchedBy(launcher, 2, run.output);
      String findingId = findingSettledBy(run, inject, redAsset, detectedValue(run, redAsset));
      report(inject, redAsset);
      clearanceHelper.grant(tenantId, launcher, Set.of(redMarking));

      // Act
      report(inject, greenAsset);

      // Assert
      assertThat(statusesOf(inject, findingId))
          .isEqualTo(new Statuses(ExecutionStatus.EXECUTED, FindingStatus.OPEN));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(SettlingRun.class)
    @DisplayName(
        "given the red asset granted between two results, should settle a finding not detected"
            + " on it")
    void given_redAssetGrantedBetweenTwoResults_should_settleAFindingNotDetectedOnIt(
        SettlingRun run) throws Exception {
      // Arrange
      User launcher = launchers.get("clearedGreen");
      Inject inject = pendingInjectLaunchedBy(launcher, 2, run.output);
      String findingId = findingSettledBy(run, inject, redAsset);
      report(inject, redAsset);
      clearanceHelper.grant(tenantId, launcher, Set.of(redMarking));

      // Act
      report(inject, greenAsset);

      // Assert
      assertThat(statusesOf(inject, findingId))
          .isEqualTo(new Statuses(ExecutionStatus.EXECUTED, FindingStatus.NOT_REPRODUCED));
    }
  }

  @Nested
  @DisplayName("Trace read by a member cleared for green only")
  class TraceRead {

    @Test
    @DisplayName("given a trace naming the red asset, should not show it to the member")
    void given_traceNamingTheRedAsset_should_notShowItToTheMember() throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get("clearedGreen"), 2);
      report(inject, greenAsset, redAsset);

      // Act
      String asConnector = tracesOf(inject, connectorToken);
      String asGreenReader = tracesOf(inject, greenReaderToken);

      // Assert
      assertThatJson(asConnector)
          .node("status_main_traces[0].execution_message")
          .isEqualTo(TRACE_MESSAGE);
      assertThatJson(asGreenReader).node("status_main_traces").isArray().isEmpty();
    }

    @Test
    @DisplayName("given a trace naming the green asset only, should show it to the member")
    void given_traceNamingTheGreenAssetOnly_should_showItToTheMember() throws Exception {
      // Arrange
      Inject inject = pendingInjectLaunchedBy(launchers.get("clearedGreen"), 2);
      report(inject, greenAsset);

      // Act
      String asGreenReader = tracesOf(inject, greenReaderToken);

      // Assert
      assertThatJson(asGreenReader)
          .node("status_main_traces[0].execution_message")
          .isEqualTo(TRACE_MESSAGE);
    }
  }

  // -- Helpers --

  /**
   * The injector's COMPLETE callback: one finding per target, and a trace naming the targets. Each
   * entry carries the fields of a vulnerability and of an open port: the output type of the
   * contract reads its own.
   */
  private void report(Inject inject, Endpoint... targets) throws Exception {
    InjectExecutionInput input = new InjectExecutionInput();
    input.setMessage(TRACE_MESSAGE);
    input.setStatus(ExecutionTraceStatus.EXECUTED.name());
    input.setAction(InjectExecutionAction.complete);
    input.setContextIdentifiers(Stream.of(targets).map(Endpoint::getId).toList());
    input.setOutputStructured(
        mapper.writeValueAsString(
            Map.of(OUTPUT_FIELD, Stream.of(targets).map(this::entry).toList())));
    mvc.perform(
            post(INJECT_URI + "/execution/callback/" + inject.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + connectorToken)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk());
  }

  private Map<String, String> entry(Endpoint asset) {
    String id = redAsset.getId().equals(asset.getId()) ? RED_FINDING : GREEN_FINDING;
    return Map.of(
        ID,
        id,
        HOST,
        asset.getHostname(),
        SEVERITY,
        "high",
        ASSET_ID,
        asset.getId(),
        PORT_FIELD,
        PORT,
        SERVICE_FIELD,
        SERVICE);
  }

  /** The value of the finding the inject's output makes of the entry of this asset. */
  private String detectedValue(SettlingRun run, Endpoint asset) {
    return switch (run) {
      case RETEST -> redAsset.getId().equals(asset.getId()) ? RED_FINDING : GREEN_FINDING;
      case RESCAN -> asset.getHostname() + ":" + PORT + " (" + SERVICE + ")";
    };
  }

  /** The two runs that settle an open finding they do not detect, and the output of their scan. */
  enum SettlingRun {
    RETEST(ContractOutputType.CVE),
    RESCAN(ContractOutputType.PortsScan);

    private final ContractOutputType output;

    SettlingRun(ContractOutputType output) {
      this.output = output;
    }
  }

  /**
   * An open finding of another value on the asset that the inject settles: a finding whose re-test
   * is the inject, or a port finding of an earlier run of the same scan.
   */
  private String findingSettledBy(SettlingRun run, Inject inject, Endpoint asset) {
    return findingSettledBy(
        run, inject, asset, FindingFixture.createDefaultCveFindingWithRandomTitle().getValue());
  }

  /** The same, with the given value. */
  private String findingSettledBy(SettlingRun run, Inject inject, Endpoint asset, String value) {
    Finding finding = FindingFixture.createDefaultCveFindingWithRandomTitle();
    finding.setTenant(new Tenant(tenantId));
    finding.setType(run.output);
    finding.setValue(value);
    return clearanceHelper.inTenant(
        tenantId,
        () ->
            (switch (run) {
                  case RETEST -> retestedBy(finding, inject);
                  case RESCAN -> foundByAnEarlierRunOf(finding, inject);
                })
                .withLocation(
                    findingLocationComposer.forFindingLocation(
                        FindingLocationFixture.createAssetLocation(asset)))
                .persist()
                .get()
                .getId());
  }

  private FindingComposer.Composer retestedBy(Finding finding, Inject inject) {
    finding.setRetestInjectId(inject.getId());
    return findingComposer.forFinding(finding);
  }

  /** The earlier run has the contract and the content of the inject. */
  private FindingComposer.Composer foundByAnEarlierRunOf(Finding finding, Inject inject) {
    Inject earlierRun = InjectFixture.getDefaultInject();
    earlierRun.setInjectorContract(inject.getInjectorContract().orElseThrow());
    earlierRun.setContent(inject.getContent());
    return findingComposer
        .forFinding(finding)
        .withInject(injectComposer.forInject(earlierRun).withTenant(new Tenant(tenantId)));
  }

  private record Statuses(ExecutionStatus inject, FindingStatus finding) {}

  /** The final status of the inject and the status of the finding, as their owner reads them. */
  private Statuses statusesOf(Inject inject, String findingId) {
    return clearanceHelper.inTenant(
        tenantId,
        () ->
            new Statuses(
                injectRepository
                    .findById(inject.getId())
                    .orElseThrow()
                    .getStatus()
                    .orElseThrow()
                    .getName(),
                findingRepository.findById(findingId).orElseThrow().getStatus()));
  }

  /** Value to asset id of the inject's findings, as their owner reads them. */
  private Map<String, String> findingLocationsOf(Inject inject) {
    return clearanceHelper.inTenant(
        tenantId,
        () ->
            findingRepository.findAllByInjectIdAndTenantId(inject.getId(), tenantId).stream()
                .collect(Collectors.toMap(Finding::getValue, this::assetIdOf)));
  }

  private String assetIdOf(Finding finding) {
    return finding.getLocation() == null || finding.getLocation().getAsset() == null
        ? UNKNOWN_LOCATION
        : finding.getLocation().getAsset().getId();
  }

  /** The targets of each stored trace carrying the reported message. */
  private List<List<String>> traceTargetsOf(Inject inject) {
    return clearanceHelper.inTenant(
        tenantId,
        () ->
            injectRepository
                .findById(inject.getId())
                .orElseThrow()
                .getStatus()
                .orElseThrow()
                .getTraces()
                .stream()
                .filter(trace -> TRACE_MESSAGE.equals(trace.getMessage()))
                .map(ExecutionTrace::getIdentifiers)
                .toList());
  }

  /** The inject's status and its traces, as the holder of the token reads them. */
  private String tracesOf(Inject inject, String token) throws Exception {
    return mvc.perform(
            get(INJECT_URI + "/status-all-traces")
                .param("injectId", inject.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private Inject pendingInjectLaunchedBy(User launcher, int targetCount) {
    return pendingInjectLaunchedBy(launcher, targetCount, ContractOutputType.CVE);
  }

  /**
   * A pending atomic testing whose contract declares a finding output of the given type whose
   * entries name assets, dispatched to the given number of targets.
   */
  private Inject pendingInjectLaunchedBy(
      User launcher, int targetCount, ContractOutputType outputType) {
    InjectorContractContentOutputElement output = new InjectorContractContentOutputElement();
    output.setField(OUTPUT_FIELD);
    output.setType(outputType);
    output.setLabels(new String[0]);
    output.setMultiple(true);
    output.setFindingCompatible(true);
    ObjectNode content = mapper.createObjectNode();
    content.set("outputs", mapper.valueToTree(List.of(output)));
    content.set(CONTRACT_CONTENT_FIELDS, mapper.createArrayNode());
    Inject inject = InjectFixture.getDefaultInject();
    inject.setLaunchedBy(launcher);
    InjectStatus status = InjectStatusFixture.createPendingInjectStatus();
    status.setExpectedAgentCount(targetCount);
    return clearanceHelper.inTenant(
        tenantId,
        () ->
            injectComposer
                .forInject(inject)
                .withTenant(new Tenant(tenantId))
                .withInjectorContract(
                    injectorContractComposer
                        .forInjectorContract(
                            InjectorContractFixture.createInjectorContract(content))
                        .withTenant(new Tenant(tenantId)))
                .withInjectStatus(injectStatusComposer.forInjectStatus(status))
                .persist()
                .get());
  }
}

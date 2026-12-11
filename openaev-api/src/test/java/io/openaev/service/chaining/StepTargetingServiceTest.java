package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.chaining.StepTargetingService.StepTargeting;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("StepTargetingService")
class StepTargetingServiceTest {

  @Mock private InjectorContractService injectorContractService;
  @Mock private ConditionService conditionService;

  @Spy private ObjectMapper mapper = new ObjectMapper();

  @InjectMocks private StepTargetingService stepTargetingService;

  @BeforeEach
  void callRealTargetSupportCheck() {
    lenient().doCallRealMethod().when(injectorContractService).checkTargetSupport(any(), any());
  }

  // ---------------------------------------------------------------------------
  // Step data fixtures (mirror the serialized inject baked into chaining steps)
  // ---------------------------------------------------------------------------

  /** A payload (technical) step: implant command running on an endpoint. */
  private static final String PAYLOAD_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-payload",
      "injector_contract_payload":{"payload_type":"Command"}}}
      """;

  /** An audience (tabletop) step: email contract, team-based fields only. */
  private static final String EMAIL_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-email",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"},{\\"key\\":\\"subject\\",\\"type\\":\\"text\\"}]}"},
      "inject_all_teams":false,"inject_teams":[]}
      """;

  /** A technical step whose contract snapshot exposes an asset field. */
  private static final String ASSET_FIELD_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-asset",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"assets\\",\\"type\\":\\"asset\\"}]}"}}
      """;

  /** An external-injector step (nmap-like) driven by the target_selector field key. */
  private static final String TARGET_SELECTOR_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-nmap",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"target_selector\\",\\"type\\":\\"select\\"}]}"}}
      """;

  /** A step with neither target nor team field: an OSINT discovery from a seed domain. */
  private static final String NO_TARGET_FIELD_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-discovery",
      "injector_contract_content":
      "{\\"fields\\":[{\\"key\\":\\"domain\\",\\"type\\":\\"text\\"}]}"}}
      """;

  private static final String LIVE_CONTRACT_ID = "contract-live";

  /** A step with no content snapshot: its contract is read live. */
  private static final String LIVE_CONTRACT_STEP_DATA =
      """
      {"inject_injector_contract":{"injector_contract_id":"contract-live"}}
      """;

  private static final String STEP_TENANT_ID = "step-targeting-tenant";

  private Step stepWithData(String data) {
    return Step.builder().data(data).tenant(new Tenant(STEP_TENANT_ID)).build();
  }

  // ---------------------------------------------------------------------------
  // hasPayload
  // ---------------------------------------------------------------------------

  @Test
  @DisplayName("hasPayload - payload contract in step data returns true")
  void givenPayloadContract_whenCheckingHasPayload_thenTrue() {
    assertThat(stepTargetingService.hasPayload(stepWithData(PAYLOAD_STEP_DATA))).isTrue();
  }

  @Test
  @DisplayName("hasPayload - contract without payload returns false")
  void givenContractWithoutPayload_whenCheckingHasPayload_thenFalse() {
    assertThat(stepTargetingService.hasPayload(stepWithData(EMAIL_STEP_DATA))).isFalse();
  }

  @Test
  @DisplayName("hasPayload - step without data returns false")
  void givenStepWithoutData_whenCheckingHasPayload_thenFalse() {
    assertThat(stepTargetingService.hasPayload(stepWithData(null))).isFalse();
  }

  // ---------------------------------------------------------------------------
  // isAssetCentric
  // ---------------------------------------------------------------------------

  @Test
  @DisplayName("isAssetCentric - payload step is asset-centric without any contract lookup")
  void givenPayloadStep_whenClassifying_thenAssetCentricWithoutLookup() {
    assertThat(stepTargetingService.isAssetCentric(stepWithData(PAYLOAD_STEP_DATA))).isTrue();
    verifyNoInteractions(injectorContractService);
  }

  @Test
  @DisplayName("isAssetCentric - email contract snapshot (team fields only) is audience-centric")
  void givenEmailSnapshot_whenClassifying_thenAudienceCentric() {
    assertThat(stepTargetingService.isAssetCentric(stepWithData(EMAIL_STEP_DATA))).isFalse();
    verifyNoInteractions(injectorContractService);
  }

  @Test
  @DisplayName("isAssetCentric - contract snapshot with an asset field is asset-centric")
  void givenAssetFieldSnapshot_whenClassifying_thenAssetCentric() {
    assertThat(stepTargetingService.isAssetCentric(stepWithData(ASSET_FIELD_STEP_DATA))).isTrue();
  }

  @Test
  @DisplayName("isAssetCentric - contract snapshot with a target_selector field is asset-centric")
  void givenTargetSelectorSnapshot_whenClassifying_thenAssetCentric() {
    assertThat(stepTargetingService.isAssetCentric(stepWithData(TARGET_SELECTOR_STEP_DATA)))
        .isTrue();
  }

  @Test
  @DisplayName("isAssetCentric - unresolvable contract defaults to asset-centric")
  void givenNoContractInfo_whenClassifying_thenDefaultsToAssetCentric() {
    assertThat(stepTargetingService.isAssetCentric(stepWithData("{}"))).isTrue();
  }

  @Test
  @DisplayName("isAssetCentric - non-primitive contract id falls back to asset-centric, no lookup")
  void givenMalformedContractId_whenClassifying_thenDefaultsToAssetCentricWithoutLookup() {
    String data =
        """
        {"inject_injector_contract":{"injector_contract_id":{"unexpected":"object"}}}
        """;
    assertThat(stepTargetingService.isAssetCentric(stepWithData(data))).isTrue();
    verifyNoInteractions(injectorContractService);
  }

  @Test
  @DisplayName("isAssetCentric - no content snapshot falls back to the live contract")
  void givenNoSnapshot_whenClassifying_thenFallsBackToLiveContract() {
    String data =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-live"}}
        """;
    InjectorContract liveContract = new InjectorContract();
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode content = mapper.createObjectNode();
    content
        .putArray(InjectorContract.CONTRACT_CONTENT_FIELDS)
        .addObject()
        .put(InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY, "teams")
        .put(InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE, "team");
    liveContract.setConvertedContent(content);
    when(injectorContractService.injectorContractInTenant("contract-live", STEP_TENANT_ID))
        .thenReturn(liveContract);

    assertThat(stepTargetingService.isAssetCentric(stepWithData(data))).isFalse();
  }

  // ---------------------------------------------------------------------------
  // classifyTargeting
  // ---------------------------------------------------------------------------

  static Stream<Arguments> snapshotSteps() {
    return Stream.of(
        Arguments.of(
            "email contract snapshot with a team field", EMAIL_STEP_DATA, StepTargeting.AUDIENCE),
        Arguments.of(
            "contract snapshot with neither target nor team field",
            NO_TARGET_FIELD_STEP_DATA,
            StepTargeting.NONE),
        Arguments.of("payload step", PAYLOAD_STEP_DATA, StepTargeting.ASSETS),
        Arguments.of("unresolvable contract", "{}", StepTargeting.ASSETS));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("snapshotSteps")
  @DisplayName("classifyTargeting - from the contract snapshot, without any lookup")
  void given_stepData_should_classifyItsTargets(
      String description, String data, StepTargeting expected) {
    assertThat(stepTargetingService.classifyTargeting(stepWithData(data))).isEqualTo(expected);
    verify(injectorContractService, never()).injectorContractInTenant(any(), any());
  }

  static Stream<Arguments> readableSnapshots() {
    return Stream.of(
        Arguments.of("snapshot declaring no fields", "{\"fields\":[]}", StepTargeting.NONE),
        Arguments.of("snapshot without fields", "{}", StepTargeting.AUDIENCE),
        Arguments.of("snapshot with null fields", "{\"fields\":null}", StepTargeting.AUDIENCE),
        Arguments.of(
            "snapshot whose fields is not an array",
            "{\"fields\":\"teams\"}",
            StepTargeting.AUDIENCE),
        Arguments.of(
            "snapshot with a non-object entry before a team field",
            "{\"fields\":[\"teams\",{\"key\":\"teams\",\"type\":\"team\"}]}",
            StepTargeting.AUDIENCE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("readableSnapshots")
  @DisplayName("classifyTargeting - a readable snapshot decides without any lookup")
  void given_readableSnapshot_should_decideWithoutLookup(
      String description, String snapshot, StepTargeting expected) {
    // Arrange
    Step step = stepWithContractContent(new JsonPrimitive(snapshot));

    // Act / Assert
    assertThat(stepTargetingService.classifyTargeting(step)).isEqualTo(expected);
    verify(injectorContractService, never()).injectorContractInTenant(any(), any());
  }

  static Stream<Arguments> unreadableSnapshots() {
    JsonObject teamFieldsObject = new JsonObject();
    teamFieldsObject.addProperty("fields", "[{\"type\":\"team\"}]");
    return Stream.of(
        Arguments.of("snapshot that is not a JSON string", teamFieldsObject),
        Arguments.of("snapshot that is not a JSON object", new JsonPrimitive("[]")),
        Arguments.of("snapshot that is not valid JSON", new JsonPrimitive("{")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unreadableSnapshots")
  @DisplayName("classifyTargeting - an unreadable snapshot falls back to the live contract")
  void given_unreadableSnapshot_should_fallBackToLiveContract(
      String description, JsonElement snapshot) {
    // Arrange
    when(injectorContractService.injectorContractInTenant(LIVE_CONTRACT_ID, STEP_TENANT_ID))
        .thenReturn(liveContract(contentWithFieldType("text")));

    // Act / Assert
    assertThat(stepTargetingService.classifyTargeting(stepWithContractContent(snapshot)))
        .isEqualTo(StepTargeting.NONE);
  }

  static Stream<Arguments> liveContractContents() {
    return Stream.of(
        Arguments.of("live contract without content", null, StepTargeting.AUDIENCE),
        Arguments.of(
            "live contract content without fields",
            new ObjectMapper().createObjectNode(),
            StepTargeting.AUDIENCE),
        Arguments.of(
            "live contract fields not an array",
            new ObjectMapper()
                .createObjectNode()
                .put(InjectorContract.CONTRACT_CONTENT_FIELDS, "x"),
            StepTargeting.AUDIENCE),
        Arguments.of(
            "live contract with neither target nor team field",
            contentWithFieldType("text"),
            StepTargeting.NONE),
        Arguments.of(
            "live contract with a team field",
            contentWithFieldType(InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE_TEAM),
            StepTargeting.AUDIENCE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("liveContractContents")
  @DisplayName("classifyTargeting - no content snapshot falls back to the live contract")
  void given_noSnapshot_should_readLiveContract(
      String description, ObjectNode liveContent, StepTargeting expected) {
    // Arrange
    when(injectorContractService.injectorContractInTenant(LIVE_CONTRACT_ID, STEP_TENANT_ID))
        .thenReturn(liveContract(liveContent));

    // Act / Assert
    assertThat(stepTargetingService.classifyTargeting(stepWithData(LIVE_CONTRACT_STEP_DATA)))
        .isEqualTo(expected);
    verify(injectorContractService).injectorContractInTenant(LIVE_CONTRACT_ID, STEP_TENANT_ID);
  }

  @Test
  @DisplayName("classifyTargeting - a live contract that cannot be resolved stays asset-centric")
  void given_liveContractLookupFails_should_classifyAsAssets() {
    // Arrange
    when(injectorContractService.injectorContractInTenant(LIVE_CONTRACT_ID, STEP_TENANT_ID))
        .thenThrow(new IllegalStateException("contract lookup failed"));

    // Act / Assert
    assertThat(stepTargetingService.classifyTargeting(stepWithData(LIVE_CONTRACT_STEP_DATA)))
        .isEqualTo(StepTargeting.ASSETS);
  }

  private Step stepWithContractContent(JsonElement content) {
    JsonObject contract = new JsonObject();
    contract.addProperty("injector_contract_id", LIVE_CONTRACT_ID);
    contract.add(InjectorContract.INJECTOR_CONTRACT_CONTENT, content);
    JsonObject data = new JsonObject();
    data.add("inject_injector_contract", contract);
    return stepWithData(data.toString());
  }

  private static ObjectNode contentWithFieldType(String type) {
    ObjectNode content = new ObjectMapper().createObjectNode();
    content
        .putArray(InjectorContract.CONTRACT_CONTENT_FIELDS)
        .addObject()
        .put(InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY, "field")
        .put(InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE, type);
    return content;
  }

  private static InjectorContract liveContract(ObjectNode content) {
    InjectorContract contract = new InjectorContract();
    contract.setConvertedContent(content);
    return contract;
  }

  // ---------------------------------------------------------------------------
  // hasExplicitAudience / hasExplicitTechnicalTargets
  // ---------------------------------------------------------------------------

  @Test
  @DisplayName("hasExplicitAudience - all-teams mode counts as explicit audience")
  void givenAllTeams_whenCheckingExplicitAudience_thenTrue() {
    String data = "{\"inject_all_teams\":true}";
    assertThat(stepTargetingService.hasExplicitAudience(stepWithData(data))).isTrue();
  }

  @Test
  @DisplayName("hasExplicitAudience - teams picked in the drawer count as explicit audience")
  void givenDrawerTeams_whenCheckingExplicitAudience_thenTrue() {
    String data = "{\"inject_all_teams\":false,\"inject_teams\":[\"team-1\"]}";
    assertThat(stepTargetingService.hasExplicitAudience(stepWithData(data))).isTrue();
  }

  @Test
  @DisplayName("hasExplicitAudience - empty audience returns false")
  void givenNoAudience_whenCheckingExplicitAudience_thenFalse() {
    assertThat(stepTargetingService.hasExplicitAudience(stepWithData(EMAIL_STEP_DATA))).isFalse();
  }

  @Test
  @DisplayName("hasExplicitTechnicalTargets - assets picked in the drawer count as explicit")
  void givenDrawerAssets_whenCheckingExplicitTechnicalTargets_thenTrue() {
    String data = "{\"inject_assets\":[\"asset-1\"]}";
    assertThat(stepTargetingService.hasExplicitTechnicalTargets(stepWithData(data))).isTrue();
  }

  @Test
  @DisplayName("hasExplicitTechnicalTargets - manual targets in content count as explicit")
  void givenManualTargets_whenCheckingExplicitTechnicalTargets_thenTrue() {
    String data =
        "{\"inject_content\":{\"target_selector\":\"manual\",\"targets\":\"10.0.0.1,10.0.0.2\"}}";
    assertThat(stepTargetingService.hasExplicitTechnicalTargets(stepWithData(data))).isTrue();
  }

  @Test
  @DisplayName("hasExplicitTechnicalTargets - no targets returns false")
  void givenNoTargets_whenCheckingExplicitTechnicalTargets_thenFalse() {
    assertThat(stepTargetingService.hasExplicitTechnicalTargets(stepWithData(PAYLOAD_STEP_DATA)))
        .isFalse();
  }

  // ---------------------------------------------------------------------------
  // hasTargetFeedingMapperConditions
  // ---------------------------------------------------------------------------

  private Condition mapperTo(String contentKey) {
    Condition mapperCondition = new Condition();
    mapperCondition.setType(ConditionType.MAPPER);
    mapperCondition.setKey(contentKey);
    return mapperCondition;
  }

  @Test
  @DisplayName("target-feeding mappers - unsaved step (null id) never hits the condition lookup")
  void givenUnsavedStep_whenCheckingTargetFeedingMappers_thenFalseWithoutLookup() {
    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(stepWithData("{}"), true))
        .isFalse();
    verifyNoInteractions(conditionService);
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into manual targets counts for a technical step")
  void givenMapperIntoTargets_whenCheckingTechnicalAxis_thenTrue() {
    Step step = stepWithData(TARGET_SELECTOR_STEP_DATA);
    step.setId("step-1");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-1")))
        .thenReturn(Map.of("step-1", List.of(mapperTo("targets"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, true)).isTrue();
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into a command argument does not count")
  void givenMapperIntoCommandArgument_whenCheckingTechnicalAxis_thenFalse() {
    Step step = stepWithData(PAYLOAD_STEP_DATA);
    step.setId("step-2");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-2")))
        .thenReturn(Map.of("step-2", List.of(mapperTo("target_ip"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, true)).isFalse();
  }

  static Stream<Arguments> technicalMapperContractKeys() {
    return Stream.of(
        Arguments.of("mapper into an asset-typed contract field counts", "scan_hosts", true),
        Arguments.of("mapper into a text contract field does not count", "port", false),
        Arguments.of("mapper into a key the contract does not declare does not count", "x", false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("technicalMapperContractKeys")
  @DisplayName("target-feeding mappers - a technical mapper reads its field type from the snapshot")
  void given_technicalMapperIntoContractField_should_countOnlyAssetTypedFields(
      String description, String contentKey, boolean expected) {
    // Arrange
    Step step =
        stepWithContractContent(
            new JsonPrimitive(
                "{\"fields\":[{\"key\":\"port\",\"type\":\"text\"},"
                    + "{\"key\":\"scan_hosts\",\"type\":\"asset\"}]}"));
    step.setId("step-custom");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-custom")))
        .thenReturn(Map.of("step-custom", List.of(mapperTo(contentKey))));

    // Act / Assert
    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, true))
        .isEqualTo(expected);
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into recipients counts for an audience step")
  void givenMapperIntoRecipients_whenCheckingAudienceAxis_thenTrue() {
    Step step = stepWithData(EMAIL_STEP_DATA);
    step.setId("step-3");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-3")))
        .thenReturn(Map.of("step-3", List.of(mapperTo("recipients"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, false)).isTrue();
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into the email subject does not count")
  void givenMapperIntoSubject_whenCheckingAudienceAxis_thenFalse() {
    Step step = stepWithData(EMAIL_STEP_DATA);
    step.setId("step-4");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-4")))
        .thenReturn(Map.of("step-4", List.of(mapperTo("subject"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, false)).isFalse();
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into a team-typed contract field does NOT count")
  void givenMapperIntoTeamTypedField_whenCheckingAudienceAxis_thenFalse() {
    // Custom field key resolved as team-typed through the contract snapshot. Runtime mapping only
    // writes into inject_content and never populates the Inject#teams relation that recipient
    // resolution reads, so a team-field mapper must not suppress the scope fallback or the
    // missing-audience health check (the step would execute with zero recipients).
    String data =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-email",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"custom_audience\\",\\"type\\":\\"team\\"}]}"}}
        """;
    Step step = stepWithData(data);
    step.setId("step-5");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-5")))
        .thenReturn(Map.of("step-5", List.of(mapperTo("custom_audience"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, false)).isFalse();
  }

  @Test
  @DisplayName("target-feeding mappers - mapper into the teams content key does NOT count")
  void givenMapperIntoTeamsContentKey_whenCheckingAudienceAxis_thenFalse() {
    // Same rationale as the team-typed field: nothing resolves a mapped "teams" content value
    // into the Inject#teams relation at execution time.
    Step step = stepWithData(EMAIL_STEP_DATA);
    step.setId("step-7");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-7")))
        .thenReturn(Map.of("step-7", List.of(mapperTo("teams"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, false)).isFalse();
  }

  @Test
  @DisplayName("target-feeding mappers - non-MAPPER conditions never count")
  void givenOnlyDependConditions_whenCheckingTargetFeedingMappers_thenFalse() {
    Step step = stepWithData(EMAIL_STEP_DATA);
    step.setId("step-6");
    Condition dependCondition = new Condition();
    dependCondition.setType(ConditionType.DEPEND_ON);
    dependCondition.setKey("recipients");
    when(conditionService.findAllConditionsByStepIds(Set.of("step-6")))
        .thenReturn(Map.of("step-6", List.of(dependCondition)));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(step, false)).isFalse();
  }

  @Test
  @DisplayName("target-feeding mappers - template-linked mappers are found from the ready step")
  void givenTemplateLinkedMapper_whenCheckingFromReadyStep_thenTrue() {
    Step template = Step.builder().build();
    template.setId("template-1");
    Step readyStep = stepWithData(EMAIL_STEP_DATA);
    readyStep.setId("ready-1");
    readyStep.setStepTemplate(template);
    when(conditionService.findAllConditionsByStepIds(
            new LinkedHashSet<>(List.of("ready-1", "template-1"))))
        .thenReturn(Map.of("template-1", List.of(mapperTo("recipients"))));

    assertThat(stepTargetingService.hasTargetFeedingMapperConditions(readyStep, false)).isTrue();
  }

  // ---------------------------------------------------------------------------
  // readsTargetFromOwnField
  // ---------------------------------------------------------------------------

  /** Step data of a contract with these field keys, holding this inject content. */
  private static String seedStepData(List<String> contractFieldKeys, String content) {
    JsonObject contract = new JsonObject();
    contract.addProperty("injector_contract_id", "contract-discovery");
    if (contractFieldKeys != null) {
      JsonArray fields = new JsonArray();
      contractFieldKeys.forEach(
          key -> {
            JsonObject field = new JsonObject();
            field.addProperty("key", key);
            field.addProperty("type", "text");
            fields.add(field);
          });
      JsonObject contractContent = new JsonObject();
      contractContent.add("fields", fields);
      contract.addProperty("injector_contract_content", contractContent.toString());
    }
    JsonObject data = new JsonObject();
    data.add("inject_injector_contract", contract);
    if (content != null) {
      data.add("inject_content", JsonParser.parseString(content));
    }
    return data.toString();
  }

  private static final List<String> DISCOVERY_FIELDS = List.of("target_selector", "hostname");
  private static final List<String> SCAN_FIELDS = List.of("target_selector", "targets");

  static Stream<Arguments> seedSteps() {
    return Stream.of(
        Arguments.of(
            "manual on a contract with no targets field",
            seedStepData(DISCOVERY_FIELDS, "{\"target_selector\":\"manual\"}"),
            true),
        Arguments.of(
            "manual as a one-element array",
            seedStepData(DISCOVERY_FIELDS, "{\"target_selector\":[\"manual\"]}"),
            true),
        Arguments.of(
            "assets mode",
            seedStepData(DISCOVERY_FIELDS, "{\"target_selector\":\"asset-groups\"}"),
            false),
        Arguments.of(
            "manual on a contract with a targets field",
            seedStepData(SCAN_FIELDS, "{\"target_selector\":\"manual\"}"),
            false),
        Arguments.of(
            "manual with no contract snapshot",
            seedStepData(null, "{\"target_selector\":\"manual\"}"),
            false),
        Arguments.of("no inject content", seedStepData(DISCOVERY_FIELDS, null), false),
        Arguments.of(
            "inject content not an object", seedStepData(DISCOVERY_FIELDS, "\"x\""), false),
        Arguments.of("no target selector", seedStepData(DISCOVERY_FIELDS, "{}"), false),
        Arguments.of(
            "several target selectors",
            seedStepData(DISCOVERY_FIELDS, "{\"target_selector\":[\"manual\",\"assets\"]}"),
            false),
        Arguments.of(
            "target selector not a value",
            seedStepData(DISCOVERY_FIELDS, "{\"target_selector\":{\"mode\":\"manual\"}}"),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("seedSteps")
  @DisplayName("readsTargetFromOwnField - only a manual step on a contract without targets field")
  void given_stepData_should_tellWhetherItReadsItsTargetFromItsOwnField(
      String description, String data, boolean expected) {
    assertThat(stepTargetingService.readsTargetFromOwnField(stepWithData(data)))
        .isEqualTo(expected);
  }
}

package io.openaev.api.chaining;

import static io.openaev.api.chaining.WorkflowApi.TENANT_WORKFLOW_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.WorkflowFixture.getDefaultWorkflowScopeRuleInputList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.chaining.dto.WorkflowConfigurationInput;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.service.chaining.WorkflowService;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Workflow API integration tests")
class WorkflowApiTest extends IntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @Autowired private StepComposer stepComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private InjectorFixture injectorFixture;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private static final String COMMAND_EXECUTOR = "PowerShell";
  private static final String COMMAND_LINE = "Get-Process";

  private String originalDevFeatures;

  @BeforeEach
  void enableChainingFeature() {
    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    when(enterpriseEditionService.isLicenseActive(any())).thenReturn(true);
    clearFeatureCache();
  }

  @AfterEach
  void restoreDevFeatures() {
    openAEVConfig.setEnabledDevFeatures(originalDevFeatures);
    clearFeatureCache();
  }

  private void clearFeatureCache() {
    var cache = cacheManager.getCache("global");
    if (cache != null) {
      cache.clear();
    }
  }

  @Test
  @DisplayName("Fetch Workflow Configuration should return configuration for a template workflow")
  void getWorkflowConfiguration_shouldReturnConfiguration() throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    setWorkflowConfiguration(workflow, true, 3, 10, true, 3660);

    // -- EXECUTE --
    String response =
        mockMvc
            .perform(get(workflowConfigurationUri(workflow.getId())).with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    JsonNode body = new ObjectMapper().readTree(response);
    assertTrue(body.get("workflow_configuration_rate_limit_enabled").asBoolean());
    assertEquals(3, body.get("workflow_configuration_max_attempts").asInt());
    assertEquals(10, body.get("workflow_configuration_max_temporal_rate_seconds").asInt());
    assertTrue(body.get("workflow_configuration_timeout_enabled").asBoolean());
    assertEquals(3660, body.get("workflow_configuration_timeout_seconds").asLong());
    assertTrue(body.get("workflow_configuration_safe_mode_enabled").asBoolean());
  }

  @Test
  @DisplayName("Fetch Workflow Configuration should return 404 when workflow does not exist")
  void getWorkflowConfiguration_shouldReturnNotFoundWhenWorkflowMissing() throws Exception {
    // -- PREPARE --
    String workflowId = "missing-workflow-id";

    // -- EXECUTE --
    String response =
        mockMvc
            .perform(get(workflowConfigurationUri(workflowId)).with(csrf()))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    assertEquals(
        "Element not found: Workflow TEMPLATE not found. Workflow ID : " + workflowId,
        JsonPath.read(response, "$.message"));
  }

  @Test
  @DisplayName("Update Workflow Configuration should update and persist inline configuration")
  void updateWorkflowConfiguration_shouldUpdateAndPersistConfiguration() throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();

    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(7)
            .maxTemporalRateSeconds(15L)
            .timeoutEnabled(true)
            .timeoutSeconds(5400L) // 1 h 30 min
            .safeModeEnabled(false)
            .build();

    // -- EXECUTE --
    String response =
        mockMvc
            .perform(
                put(workflowConfigurationUri(workflow.getId()))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input))
                    .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT RESPONSE --
    JsonNode body = new ObjectMapper().readTree(response);
    assertTrue(body.get("workflow_configuration_rate_limit_enabled").asBoolean());
    assertEquals(7, body.get("workflow_configuration_max_attempts").asInt());
    assertEquals(15, body.get("workflow_configuration_max_temporal_rate_seconds").asInt());
    assertTrue(body.get("workflow_configuration_timeout_enabled").asBoolean());
    assertEquals(5400L, body.get("workflow_configuration_timeout_seconds").asLong());
    assertFalse(body.get("workflow_configuration_safe_mode_enabled").asBoolean());

    // -- ASSERT DATABASE (config stored inline on the workflow row) --
    Workflow saved = workflowRepository.findById(workflow.getId()).orElseThrow();
    assertTrue(saved.isRateLimitEnabled());
    assertEquals(7, saved.getMaxAttempts());
    assertEquals(15L, saved.getMaxTemporalRateSeconds());
    assertTrue(saved.isTimeoutEnabled());
    assertEquals(5400L, saved.getTimeoutSeconds());
    assertFalse(saved.isSafeModeEnabled());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should return 400 when rate limit max attempts is below minimum")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenMaxAttemptsBelowMin()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(0) // below @Min(1)
            .maxTemporalRateSeconds(10L)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should return 400 when rate limit max attempts exceeds maximum")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenMaxAttemptsAboveMax()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(100) // above @Max(99)
            .maxTemporalRateSeconds(10L)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should return 400 when max temporal rate seconds is below minimum")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenMaxTemporalRateSecondsBelowMin()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(3)
            .maxTemporalRateSeconds(0L) // below @Min(1)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should return 400 when max temporal rate seconds exceeds maximum")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenMaxTemporalRateSecondsAboveMax()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(3)
            .maxTemporalRateSeconds(6000L) // above @Max(5940)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should return 400 when timeout seconds exceed maximum")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenTimeoutSecondsAboveMax()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .timeoutEnabled(true)
            .timeoutSeconds(86401L) // above @Max(86400)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Update Workflow Configuration should return 400 when timeout seconds are negative")
  void updateWorkflowConfiguration_shouldReturnBadRequestWhenTimeoutSecondsNegative()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();
    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .timeoutEnabled(true)
            .timeoutSeconds(-1L) // below @Min(60)
            .safeModeEnabled(true)
            .build();

    // -- EXECUTE & ASSERT --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Update workflow configuration should persist scope rules with expected value types")
  void updateWorkflowConfiguration_shouldPersistScopeRulesWithExpectedValueTypes()
      throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();

    WorkflowConfigurationInput input =
        WorkflowConfigurationInput.builder()
            .rateLimitEnabled(true)
            .maxAttempts(7)
            .maxTemporalRateSeconds(15L)
            .timeoutEnabled(true)
            .timeoutSeconds(5400L)
            .safeModeEnabled(false)
            .workflowScopeRules(getDefaultWorkflowScopeRuleInputList())
            .build();

    // -- EXECUTE --
    mockMvc
        .perform(
            put(workflowConfigurationUri(workflow.getId()))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk());

    // -- ASSERT DATABASE --
    Workflow saved = workflowRepository.findById(workflow.getId()).orElseThrow();
    List<WorkflowScopeRule> rules = saved.getWorkflowScopeRules();

    assertEquals(5, rules.size());
    assertEquals(3, saved.getAllowlist().size());
    assertEquals(2, saved.getDenylist().size());

    WorkflowScopeRule ipRule =
        saved.getAllowlist().stream()
            .filter(r -> "10.10.10.10".equals(r.getRuleValue()))
            .findFirst()
            .orElseThrow();
    assertEquals(ScopeRuleValueType.IP, ipRule.getValueType());
    assertEquals(ScopeRuleSelectedMode.ALLOWLIST, ipRule.getSelectedMode());
    assertSame(saved, ipRule.getWorkflow());

    WorkflowScopeRule domainRule =
        saved.getAllowlist().stream()
            .filter(r -> "example.org".equals(r.getRuleValue()))
            .findFirst()
            .orElseThrow();
    assertEquals(ScopeRuleValueType.DOMAIN, domainRule.getValueType());

    WorkflowScopeRule assetRule =
        saved.getAllowlist().stream()
            .filter(r -> "asset-123".equals(r.getRuleValue()))
            .findFirst()
            .orElseThrow();
    assertEquals(ScopeRuleValueType.ASSET_ID, assetRule.getValueType());

    WorkflowScopeRule subnetRule =
        saved.getDenylist().stream()
            .filter(r -> "10.10.10.0/24".equals(r.getRuleValue()))
            .findFirst()
            .orElseThrow();
    assertEquals(ScopeRuleValueType.IP_SUBNET, subnetRule.getValueType());
    assertEquals(ScopeRuleSelectedMode.DENYLIST, subnetRule.getSelectedMode());

    WorkflowScopeRule assetGroupRule =
        saved.getDenylist().stream()
            .filter(r -> "asset-group-1".equals(r.getRuleValue()))
            .findFirst()
            .orElseThrow();
    assertEquals(ScopeRuleValueType.ASSET_GROUP_ID, assetGroupRule.getValueType());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should use default timeout when timeoutSeconds is omitted from JSON")
  void updateWorkflowConfiguration_shouldUseDefaultTimeoutWhenOmitted() throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();

    // JSON payload without workflow_configuration_timeout_seconds
    String jsonWithoutTimeout =
        """
        {
          "workflow_configuration_rate_limit_enabled": false,
          "workflow_configuration_timeout_enabled": true,
          "workflow_configuration_safe_mode_enabled": true
        }
        """;

    // -- EXECUTE --
    String response =
        mockMvc
            .perform(
                put(workflowConfigurationUri(workflow.getId()))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(jsonWithoutTimeout)
                    .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT -- timeoutSeconds must fall back to DEFAULT_TIMEOUT_SECONDS (3600)
    JsonNode body = new ObjectMapper().readTree(response);
    assertEquals(
        WorkflowService.DEFAULT_TIMEOUT_SECONDS,
        body.get("workflow_configuration_timeout_seconds").asLong(),
        "Omitted timeoutSeconds should default to DEFAULT_TIMEOUT_SECONDS");

    Workflow saved = workflowRepository.findById(workflow.getId()).orElseThrow();
    assertEquals(WorkflowService.DEFAULT_TIMEOUT_SECONDS, saved.getTimeoutSeconds());
  }

  @Test
  @DisplayName(
      "Update Workflow Configuration should use default timeout when timeoutSeconds is explicit null in JSON")
  void updateWorkflowConfiguration_shouldUseDefaultTimeoutWhenExplicitNull() throws Exception {
    // -- PREPARE --
    Workflow workflow = createTemplateWorkflow();

    // JSON payload with explicit null for timeout_seconds
    String jsonWithNullTimeout =
        """
        {
          "workflow_configuration_rate_limit_enabled": false,
          "workflow_configuration_timeout_enabled": true,
          "workflow_configuration_timeout_seconds": null,
          "workflow_configuration_safe_mode_enabled": true
        }
        """;

    // -- EXECUTE --
    String response =
        mockMvc
            .perform(
                put(workflowConfigurationUri(workflow.getId()))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(jsonWithNullTimeout)
                    .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT -- @JsonSetter(nulls = Nulls.SKIP) should keep the default
    JsonNode body = new ObjectMapper().readTree(response);
    assertEquals(
        WorkflowService.DEFAULT_TIMEOUT_SECONDS,
        body.get("workflow_configuration_timeout_seconds").asLong(),
        "Explicit null timeoutSeconds should default to DEFAULT_TIMEOUT_SECONDS");

    Workflow saved = workflowRepository.findById(workflow.getId()).orElseThrow();
    assertEquals(WorkflowService.DEFAULT_TIMEOUT_SECONDS, saved.getTimeoutSeconds());
  }

  // -- Helpers --

  @Nested
  @DisplayName("Action details")
  class ActionDetails {

    @Test
    @DisplayName(
        "given a step using a Command payload, when reading its action details, then the command"
            + " it runs is returned")
    void given_stepUsingCommandPayload_should_returnTheCommandItRuns() throws Exception {
      // Arrange
      InjectorContract contract = persistCommandContract();
      Workflow workflow = createTemplateWorkflowWithStepUsing(contract.getId());

      // Act
      String response =
          mockMvc
              .perform(get(actionUri(workflow.getId(), contract.getId()) + "/details").with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertEquals(contract.getId(), JsonPath.read(response, "$.action.injector_contract_id"));
      assertEquals(
          Command.COMMAND_TYPE, JsonPath.read(response, "$.action.action_payload.payload_type"));
      assertEquals(COMMAND_EXECUTOR, JsonPath.read(response, "$.action_details.command_executor"));
      assertEquals(COMMAND_LINE, JsonPath.read(response, "$.action_details.command_content"));
    }

    @Test
    @DisplayName(
        "given a step using a Command payload without file, when reading its payload documents,"
            + " then none is returned")
    void given_stepUsingCommandPayload_should_returnNoPayloadDocument() throws Exception {
      // Arrange
      InjectorContract contract = persistCommandContract();
      Workflow workflow = createTemplateWorkflowWithStepUsing(contract.getId());

      // Act
      String response =
          mockMvc
              .perform(
                  get(actionUri(workflow.getId(), contract.getId()) + "/payload/documents")
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertEquals("[]", response);
    }

    @Test
    @DisplayName(
        "given a contract no step of the workflow uses, when reading its action details, then it"
            + " is not found")
    void given_contractNotUsedByWorkflow_should_returnNotFound() throws Exception {
      // Arrange
      InjectorContract contract = persistCommandContract();
      Workflow workflow = createTemplateWorkflow();

      // Act, Assert
      mockMvc
          .perform(get(actionUri(workflow.getId(), contract.getId()) + "/details").with(csrf()))
          .andExpect(status().isNotFound());
    }

    private InjectorContract persistCommandContract() {
      return injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
          .withPayload(
              payloadComposer.forPayload(
                  PayloadFixture.createCommand(COMMAND_EXECUTOR, COMMAND_LINE, null, null)))
          .persist()
          .get();
    }

    private Workflow createTemplateWorkflowWithStepUsing(String injectorContractId) {
      Workflow workflow = WorkflowFixture.getDefaultWorkflowTemplate();
      workflow.setStatus(WorkflowStatus.TEMPLATE);
      Step step = StepFixture.getDefaultStepTemplate();
      step.setData("{\"inject_injector_contract\": \"" + injectorContractId + "\"}");
      StepComposer.Composer stepGraph = stepComposer.forStep(step);
      Workflow persisted =
          workflowComposer
              .forWorkflow(workflow)
              .withSimulation(exerciseComposer.forExercise(ExerciseFixture.getExercise()))
              .withStep(stepGraph)
              .persist()
              .get();
      stepGraph.persist();
      return persisted;
    }

    private String actionUri(String workflowId, String injectorContractId) {
      return tenantUri(
          TENANT_WORKFLOW_URI + "/" + workflowId + "/injector_contracts/" + injectorContractId);
    }
  }

  private String workflowConfigurationUri(String workflowId) {
    return tenantUri(TENANT_WORKFLOW_URI + "/" + workflowId + "/configuration");
  }

  private Workflow createTemplateWorkflow() {
    Workflow workflow = WorkflowFixture.getDefaultWorkflowTemplate();
    workflow.setStatus(WorkflowStatus.TEMPLATE);
    Exercise exercise = ExerciseFixture.getExercise();

    return workflowComposer
        .forWorkflow(workflow)
        .withSimulation(exerciseComposer.forExercise(exercise))
        .persist()
        .get();
  }

  /**
   * Applies configuration values directly onto the workflow row and saves. Returns the updated
   * workflow loaded from the repository so callers can assert database state.
   */
  private Workflow setWorkflowConfiguration(
      Workflow workflow,
      boolean rateLimitEnabled,
      int maxAttempts,
      int maxTemporalRateSeconds,
      boolean timeoutEnabled,
      int timeoutSeconds) {
    workflow.setRateLimitEnabled(rateLimitEnabled);
    workflow.setMaxAttempts(maxAttempts);
    workflow.setMaxTemporalRateSeconds((long) maxTemporalRateSeconds);
    workflow.setTimeoutEnabled(timeoutEnabled);
    workflow.setTimeoutSeconds((long) timeoutSeconds);
    workflow.setSafeModeEnabled(true);
    workflowRepository.save(workflow);
    return workflowRepository.findById(workflow.getId()).orElseThrow();
  }
}

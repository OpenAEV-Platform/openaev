package io.openaev.healthcheck;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_ARTICLES;
import static io.openaev.helper.ObjectMapperHelper.openAEVJsonMapper;
import static io.openaev.injector_contract.fields.ContractText.textField;
import static io.openaev.utils.fixtures.InjectorContractFixture.*;
import static io.openaev.utils.fixtures.InjectorContractFixture.addField;
import static io.openaev.utils.fixtures.InjectorFixture.createDefaultPayloadInjector;
import static io.openaev.utils.fixtures.PayloadFixture.createCommand;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Command;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.Step;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.injectors.channel.ChannelContract;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.fixtures.CollectorFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.DomainComposer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
public class HealthCheckUtilsTest {

  private final ObjectMapper mapper = openAEVJsonMapper();

  @Autowired private HealthCheckUtils healthCheckUtils;
  @Autowired private DomainComposer domainComposer;
  @MockitoBean private PreviewFeatureService previewFeatureService;
  @Autowired private ChannelContract channelContract;

  private InjectorContract prepareInjectorContract() throws JsonProcessingException {
    Injector injector = createDefaultPayloadInjector();
    Command payloadCommand = createCommand("cmd", "whoami", List.of(), "whoami");
    return createPayloadInjectorContractWithDefaultDomain(injector, payloadCommand);
  }

  @Nested
  class MandatoryAssetTests {

    @Test
    void given_an_injector_contract_with_asset_mandatory_and_an_asset_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildAssetField(true));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_an_injector_contract_with_asset_mandatory_and_no_asset_should_not_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildAssetField(true));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertFalse(isReady);
    }

    @Test
    void given_a_mandatory_field_left_empty_should_name_it_in_the_missing_fields()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildAssetField(true));

      // -- EXECUTE --
      List<HealthCheck> checks =
          healthCheckUtils.runContentChecks(
              injectorContract,
              injectorContract.getConvertedContent(),
              false,
              new ArrayList<>(),
              new ArrayList<>(),
              new ArrayList<>(),
              new ArrayList<>());

      // -- ASSERT --
      assertEquals(List.of("assets"), HealthCheckUtils.missingMandatoryFields(checks));
      assertTrue(checks.stream().anyMatch(check -> "assets".equals(check.getField())));
    }

    @Test
    void given_an_injector_contract_with_asset_optional_and_an_asset_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildAssetField(true));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_an_injector_contract_with_asset_optional_and_not_asset_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildAssetField(false));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }
  }

  @Nested
  class MediaPressureMandatoryTeamsTests {

    private InjectorContract prepareChannelInjectorContract() throws JsonProcessingException {
      InjectorContract injectorContract = new InjectorContract();
      String content = mapper.writeValueAsString(channelContract.contracts().getFirst());
      injectorContract.setContent(content);
      injectorContract.setConvertedContent(mapper.readValue(content, ObjectNode.class));
      return injectorContract;
    }

    private ObjectNode prepareContentWithArticle() {
      ObjectNode content = mapper.createObjectNode();
      content.set(CONTRACT_ELEMENT_CONTENT_KEY_ARTICLES, mapper.createArrayNode().add("articleId"));
      content.put("emailing", false);
      return content;
    }

    @Test
    void given_media_pressure_with_article_and_no_team_should_not_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareChannelInjectorContract();
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      List<HealthCheck> healthChecks =
          healthCheckUtils.runContentChecks(
              injectorContract,
              prepareContentWithArticle(),
              allTeams,
              teams,
              assets,
              assetGroups,
              secretReferences);

      // -- ASSERT --
      assertEquals(1, healthChecks.size());
      assertEquals(HealthCheck.Type.TEAMS, healthChecks.getFirst().getType());
      assertEquals(HealthCheck.Detail.MANDATORY_CONTENT, healthChecks.getFirst().getDetail());
    }

    @Test
    void given_media_pressure_with_article_and_all_teams_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareChannelInjectorContract();
      boolean allTeams = true;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  prepareContentWithArticle(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_media_pressure_with_article_and_a_team_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareChannelInjectorContract();
      boolean allTeams = false;
      List<String> teams = List.of("teamId");
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  prepareContentWithArticle(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }
  }

  @Nested
  class MandatoryGroupTests {

    @Test
    void given_an_injector_contract_with_mandatory_groups_and_an_element_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryGroup());
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_an_injector_contract_with_mandatory_groups_and_full_elements_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryGroup());
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = List.of("assetGroupId");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_an_injector_contract_with_mandatory_groups_and_no_element_should_not_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryGroup());
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertFalse(isReady);
    }

    @Nested
    class MandatoryOnConditionTests {

      @Test
      void
          given_an_injector_contract_with_mandatory_on_condition_and_no_element_should_not_be_ready()
              throws JsonProcessingException {
        // -- PREPARE --
        InjectorContract injectorContract = prepareInjectorContract();
        addField(injectorContract, mapper, buildMandatoryOnCondition());
        boolean allTeams = false;
        List<String> teams = new ArrayList<>();
        List<String> assets = List.of();
        List<String> assetGroups = List.of();
        List<String> secretReferences = new ArrayList<>();

        // -- EXECUTE --
        boolean isReady =
            healthCheckUtils
                .runContentChecks(
                    injectorContract,
                    injectorContract.getConvertedContent(),
                    allTeams,
                    teams,
                    assets,
                    assetGroups,
                    secretReferences)
                .isEmpty();

        // -- ASSERT --
        assertFalse(isReady);
      }

      @Test
      void given_an_injector_contract_with_mandatory_on_condition_and_element_should_be_ready()
          throws JsonProcessingException {
        // -- PREPARE --
        InjectorContract injectorContract = prepareInjectorContract();
        addField(injectorContract, mapper, buildMandatoryOnCondition());
        boolean allTeams = false;
        List<String> teams = new ArrayList<>();
        List<String> assets = List.of("assetId");
        List<String> assetGroups = List.of();
        List<String> secretReferences = new ArrayList<>();

        // -- EXECUTE --
        boolean isReady =
            healthCheckUtils
                .runContentChecks(
                    injectorContract,
                    injectorContract.getConvertedContent(),
                    allTeams,
                    teams,
                    assets,
                    assetGroups,
                    secretReferences)
                .isEmpty();

        // -- ASSERT --
        assertTrue(isReady);
      }

      @Test
      void
          given_an_injector_contract_with_mandatory_on_condition_and_condition_element_should_not_be_ready()
              throws JsonProcessingException {
        // -- PREPARE --
        InjectorContract injectorContract = prepareInjectorContract();
        addField(injectorContract, mapper, buildMandatoryOnCondition());
        boolean allTeams = false;
        List<String> teams = new ArrayList<>();
        List<String> assets = List.of();
        List<String> assetGroups = List.of("assetGroupId");
        List<String> secretReferences = new ArrayList<>();

        // -- EXECUTE --
        boolean isReady =
            healthCheckUtils
                .runContentChecks(
                    injectorContract,
                    injectorContract.getConvertedContent(),
                    allTeams,
                    teams,
                    assets,
                    assetGroups,
                    secretReferences)
                .isEmpty();

        // -- ASSERT --
        assertFalse(isReady);
      }

      @Test
      void given_an_injector_contract_with_mandatory_on_condition_and_all_elements_should_be_ready()
          throws JsonProcessingException {
        // -- PREPARE --
        InjectorContract injectorContract = prepareInjectorContract();
        addField(injectorContract, mapper, buildMandatoryOnCondition());
        boolean allTeams = false;
        List<String> teams = new ArrayList<>();
        List<String> assets = List.of("assetId");
        List<String> assetGroups = List.of("assetGroupId");
        List<String> secretReferences = new ArrayList<>();

        // -- EXECUTE --
        boolean isReady =
            healthCheckUtils
                .runContentChecks(
                    injectorContract,
                    injectorContract.getConvertedContent(),
                    allTeams,
                    teams,
                    assets,
                    assetGroups,
                    secretReferences)
                .isEmpty();

        // -- ASSERT --
        assertTrue(isReady);
      }
    }
  }

  @Nested
  class MandatoryOnConditionValueTests {

    @Test
    void given_mandatory_on_condition_with_specific_value_when_condition_matches_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryOnConditionValue("assetGroupId"));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = List.of("assetGroupId");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_mandatory_on_condition_with_specific_values_when_condition_matches_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(
          injectorContract,
          mapper,
          buildMandatoryOnConditionValue(List.of("assetGroupId", "assetGroupId2")));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of("assetId");
      List<String> assetGroups = List.of("assetGroupId2");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void
        given_mandatory_on_condition_with_specific_value_when_condition_not_matches_should_not_be_ready()
            throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryOnConditionValue("assetGroupId"));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of();
      List<String> assetGroups = List.of("assetGroupId");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertFalse(isReady);
    }

    @Test
    void
        given_mandatory_on_condition_with_not_specific_value_when_condition_not_matches_should_be_ready()
            throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildMandatoryOnConditionValue("assetGroupId"));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of();
      List<String> assetGroups = List.of("assetGroupId2");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void
        given_mandatory_on_condition_with_not_specific_values_when_condition_not_matches_should_be_ready()
            throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(
          injectorContract,
          mapper,
          buildMandatoryOnConditionValue(List.of("assetGroupId", "assetGroupId3")));
      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = List.of();
      List<String> assetGroups = List.of("assetGroupId2");
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }
  }

  @Nested
  class DefaultValueTests {

    @Test
    void given_text_field_with_default_value_and_no_content_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, List.of(textField("title", "title", "Default title")));

      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertTrue(isReady);
    }

    @Test
    void given_text_field_without_default_value_and_no_content_should_not_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, List.of(textField("title", "title")));

      boolean allTeams = false;
      List<String> teams = new ArrayList<>();
      List<String> assets = new ArrayList<>();
      List<String> assetGroups = new ArrayList<>();
      List<String> secretReferences = new ArrayList<>();

      // -- EXECUTE --
      boolean isReady =
          healthCheckUtils
              .runContentChecks(
                  injectorContract,
                  injectorContract.getConvertedContent(),
                  allTeams,
                  teams,
                  assets,
                  assetGroups,
                  secretReferences)
              .isEmpty();

      // -- ASSERT --
      assertFalse(isReady);
    }
  }

  @Nested
  class ScopeDefinitionChecksTests {

    @Test
    void given_no_scope_rules_should_return_scope_definition_empty_warning() {
      // -- PREPARE --
      Workflow workflow = new Workflow();

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(
          checks.stream()
              .anyMatch(
                  check ->
                      HealthCheck.Type.SCOPE_DEFINITION.equals(check.getType())
                          && HealthCheck.Detail.EMPTY.equals(check.getDetail())));
    }

    @Test
    void given_only_denylist_scope_rules_should_return_scope_definition_empty_warning() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(buildScopeRule(ScopeRuleSelectedMode.DENYLIST, "asset-1")));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(
          checks.stream()
              .anyMatch(
                  check ->
                      HealthCheck.Type.SCOPE_DEFINITION.equals(check.getType())
                          && HealthCheck.Detail.EMPTY.equals(check.getDetail())));
    }

    @Test
    void given_allowlist_scope_rule_with_value_should_not_return_scope_definition_empty_warning() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(buildScopeRule(ScopeRuleSelectedMode.ALLOWLIST, "asset-1")));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertFalse(
          checks.stream()
              .anyMatch(
                  check ->
                      HealthCheck.Type.SCOPE_DEFINITION.equals(check.getType())
                          && HealthCheck.Detail.EMPTY.equals(check.getDetail())));
    }

    // -- Payload-type-aware checks (technical vs audience/tabletop steps) --

    @Test
    void given_audience_step_and_technical_only_scope_should_return_missing_audience_error() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.ASSET_ID, "asset-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
      assertTrue(
          checks.stream()
              .anyMatch(
                  check ->
                      HealthCheck.Detail.MISSING_AUDIENCE_TARGETS.equals(check.getDetail())
                          && HealthCheck.Status.ERROR.equals(check.getStatus())));
      // The asset entry is consumed by no step: flagged as ineffective, warning only.
      assertTrue(hasDetail(checks, HealthCheck.Detail.INEFFECTIVE_TECHNICAL_TARGETS));
      assertFalse(hasDetail(checks, HealthCheck.Detail.EMPTY));
    }

    @Test
    void given_technical_step_and_audience_only_scope_should_return_missing_technical_error() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1")));
      workflow.setSteps(List.of(buildStep(PAYLOAD_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.MISSING_TECHNICAL_TARGETS));
      assertTrue(hasDetail(checks, HealthCheck.Detail.INEFFECTIVE_AUDIENCE_TARGETS));
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
    }

    @Test
    void given_audience_step_and_scope_with_player_entry_should_return_no_check() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.PLAYER_ID, "player-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    @Test
    void given_audience_step_with_explicit_teams_should_not_require_audience_entries() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.ASSET_ID, "asset-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_EXPLICIT_TEAMS_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
    }

    @Test
    void
        given_audience_scope_entries_and_only_explicit_audience_steps_should_return_ineffective_audience_warning() {
      // -- PREPARE -- every audience step carries an explicit drawer audience that does not pick
      // the scope's team, so the team entry is never consumed and must be flagged as ineffective.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_EXPLICIT_TEAMS_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.INEFFECTIVE_AUDIENCE_TARGETS));
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
    }

    @Test
    void given_audience_scope_entries_and_scope_relying_audience_step_should_not_warn() {
      // -- PREPARE -- the audience step has no drawer audience: it consumes the scope entry.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertFalse(hasDetail(checks, HealthCheck.Detail.INEFFECTIVE_AUDIENCE_TARGETS));
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
    }

    @Test
    void given_scope_team_picked_in_explicit_audience_should_not_warn() {
      // -- PREPARE -- the drawer of a chained scenario only offers its scope teams: picking the
      // scope's team explicitly consumes the scope entry (issue #7884).
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_SCOPE_TEAM_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    @Test
    void given_scope_team_and_all_teams_audience_should_not_warn() {
      // -- PREPARE -- in a chained workflow, all-teams mode targets the whole scope audience.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_ALL_TEAMS_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    @Test
    void given_all_teams_step_and_technical_only_scope_should_return_missing_audience_error() {
      // -- PREPARE -- all-teams mode targets the scope audience, and the scope has no team/player.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.ASSET_ID, "asset-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_ALL_TEAMS_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
    }

    @Test
    void given_all_teams_step_and_player_only_scope_should_not_warn() {
      // -- PREPARE -- all-teams mode targets the whole scope audience, individual players included.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.PLAYER_ID, "player-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_ALL_TEAMS_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    @Test
    void given_scope_player_and_only_explicit_audience_steps_should_return_ineffective_warning() {
      // -- PREPARE -- the scope's team is picked in the drawer, but scope players are only
      // consumed by the fallback, which an explicit drawer audience skips.
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1"),
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.PLAYER_ID, "player-1")));
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_WITH_SCOPE_TEAM_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.INEFFECTIVE_AUDIENCE_TARGETS));
    }

    @Test
    void given_step_without_target_nor_team_field_should_not_require_audience_entries() {
      // -- PREPARE -- an OSINT discovery step (seed domain only) reaches no team: with a technical
      // scope and a technical step beside it, the launch has nothing to report (issue #10338).
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.ASSET_GROUP_ID, "group-1")));
      workflow.setSteps(
          List.of(buildStep(NO_TARGET_FIELD_STEP_DATA), buildStep(PAYLOAD_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    @Test
    void given_empty_scope_with_steps_should_only_return_empty_warning() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setSteps(List.of(buildStep(EMAIL_STEP_DATA), buildStep(PAYLOAD_STEP_DATA)));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(hasDetail(checks, HealthCheck.Detail.EMPTY));
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_AUDIENCE_TARGETS));
      assertFalse(hasDetail(checks, HealthCheck.Detail.MISSING_TECHNICAL_TARGETS));
    }

    @Test
    void given_scope_entries_but_no_steps_should_not_return_ineffective_warnings() {
      // -- PREPARE --
      Workflow workflow = new Workflow();
      workflow.setWorkflowScopeRules(
          List.of(
              buildScopeRule(ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.TEAM_ID, "team-1"),
              buildScopeRule(
                  ScopeRuleSelectedMode.ALLOWLIST, ScopeRuleValueType.ASSET_ID, "asset-1")));

      // -- EXECUTE --
      List<HealthCheck> checks = healthCheckUtils.runScopeDefinitionChecks(workflow);

      // -- ASSERT --
      assertTrue(checks.isEmpty());
    }

    /** A tabletop (email) step: contract snapshot with team fields only, nothing configured. */
    private static final String EMAIL_STEP_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-email",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"},{\\"key\\":\\"subject\\",\\"type\\":\\"text\\"}]}"},
        "inject_all_teams":false,"inject_teams":[]}
        """;

    /** The same tabletop step with teams explicitly picked in the Configure-action drawer. */
    private static final String EMAIL_STEP_WITH_EXPLICIT_TEAMS_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-email",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"}]}"},
        "inject_all_teams":false,"inject_teams":["team-9"]}
        """;

    /** The same tabletop step with the scope's team picked in the Configure-action drawer. */
    private static final String EMAIL_STEP_WITH_SCOPE_TEAM_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-email",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"}]}"},
        "inject_all_teams":false,"inject_teams":["team-1"]}
        """;

    /** The same tabletop step in all-teams mode. */
    private static final String EMAIL_STEP_WITH_ALL_TEAMS_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-email",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"teams\\",\\"type\\":\\"team\\"}]}"},
        "inject_all_teams":true,"inject_teams":[]}
        """;

    /** A step with neither target nor team field: an OSINT discovery from a seed domain. */
    private static final String NO_TARGET_FIELD_STEP_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-discovery",
        "injector_contract_content":
        "{\\"fields\\":[{\\"key\\":\\"domain\\",\\"type\\":\\"text\\"}]}"}}
        """;

    /** A technical step: payload inject running on an endpoint. */
    private static final String PAYLOAD_STEP_DATA =
        """
        {"inject_injector_contract":{"injector_contract_id":"contract-payload",
        "injector_contract_payload":{"payload_type":"Command"}}}
        """;

    private Step buildStep(String data) {
      return Step.builder().data(data).build();
    }

    private boolean hasDetail(List<HealthCheck> checks, HealthCheck.Detail detail) {
      return checks.stream()
          .anyMatch(
              check ->
                  HealthCheck.Type.SCOPE_DEFINITION.equals(check.getType())
                      && detail.equals(check.getDetail()));
    }

    private WorkflowScopeRule buildScopeRule(ScopeRuleSelectedMode mode, String value) {
      WorkflowScopeRule rule = new WorkflowScopeRule();
      rule.setSelectedMode(mode);
      rule.setRuleValue(value);
      return rule;
    }

    private WorkflowScopeRule buildScopeRule(
        ScopeRuleSelectedMode mode, ScopeRuleValueType valueType, String value) {
      WorkflowScopeRule rule = buildScopeRule(mode, value);
      rule.setValueType(valueType);
      return rule;
    }
  }

  @Nested
  class MandatoryCredentialReferenceTests {

    private List<HealthCheck> runCredentialChecks(
        InjectorContract injectorContract, List<String> secretReferences) {
      return healthCheckUtils.runContentChecks(
          injectorContract,
          injectorContract.getConvertedContent(),
          false,
          new ArrayList<>(),
          new ArrayList<>(),
          new ArrayList<>(),
          secretReferences);
    }

    @Test
    void given_a_mandatory_credential_reference_and_a_credential_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.CREDENTIAL_ASSET))
          .thenReturn(true);
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildCredentialReferenceField(true));

      // -- EXECUTE --
      List<HealthCheck> healthChecks =
          runCredentialChecks(injectorContract, List.of("credentialId"));

      // -- ASSERT --
      assertTrue(healthChecks.isEmpty());
    }

    @Test
    void given_a_mandatory_credential_reference_and_no_credential_should_not_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.CREDENTIAL_ASSET))
          .thenReturn(true);
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildCredentialReferenceField(true));

      // -- EXECUTE --
      List<HealthCheck> healthChecks = runCredentialChecks(injectorContract, new ArrayList<>());

      // -- ASSERT --
      assertEquals(1, healthChecks.size());
      assertEquals(HealthCheck.Type.CREDENTIAL_REFERENCE, healthChecks.getFirst().getType());
      assertEquals(HealthCheck.Detail.MANDATORY_CONTENT, healthChecks.getFirst().getDetail());
    }

    @Test
    void given_an_optional_credential_reference_and_no_credential_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.CREDENTIAL_ASSET))
          .thenReturn(true);
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildCredentialReferenceField(false));

      // -- EXECUTE --
      List<HealthCheck> healthChecks = runCredentialChecks(injectorContract, new ArrayList<>());

      // -- ASSERT --
      assertTrue(healthChecks.isEmpty());
    }

    @Test
    void given_a_mandatory_credential_reference_and_the_feature_disabled_should_be_ready()
        throws JsonProcessingException {
      // -- PREPARE --
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.CREDENTIAL_ASSET))
          .thenReturn(false);
      InjectorContract injectorContract = prepareInjectorContract();
      addField(injectorContract, mapper, buildCredentialReferenceField(true));

      // -- EXECUTE --
      List<HealthCheck> healthChecks = runCredentialChecks(injectorContract, new ArrayList<>());

      // -- ASSERT --
      assertTrue(healthChecks.isEmpty());
    }
  }

  @Nested
  class CollectorChecks {

    @ParameterizedTest(
        name =
            "{0} expectation, logging enabled: {1}, collector declaring [{2}] on {3}, expected"
                + " platform: {4} -> error: {5}")
    @CsvSource({
      // Logging: only a collector declaring LOGGING, on the expected platform, answers it.
      "LOGGING, true, LOGGING, SIEM, , false",
      "LOGGING, true, , SIEM, , true",
      "LOGGING, true, LOGGING, SIEM, SIEM, false",
      "LOGGING, true, LOGGING, EDR, SIEM, true",
      "LOGGING, false, , SIEM, , false",
      // Detection and Prevention: a collector declaring no type still answers them.
      "DETECTION, true, , EDR, , false",
      "DETECTION, true, LOGGING, SIEM, , true",
      "DETECTION, true, DETECTION, SIEM, EDR, true",
      "PREVENTION, true, PREVENTION, EDR, EDR, false",
      // An unknown expected platform type is skipped instead of breaking the check.
      "LOGGING, true, LOGGING, SIEM, NOT_A_PLATFORM, false",
      // Vulnerability is answered by its injector, not by a collector.
      "VULNERABILITY, true, LOGGING, SIEM, , false"
    })
    void given_collector_fulfilled_expectation_should_require_a_collector_able_to_answer_it(
        String expectationType,
        boolean loggingEnabled,
        String declaredType,
        String collectorPlatformType,
        String expectedPlatformType,
        boolean expectError) {
      // -- ARRANGE --
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION))
          .thenReturn(loggingEnabled);
      Inject inject = new Inject();
      ObjectNode content = mapper.createObjectNode();
      ObjectNode expectation =
          content.putArray("expectations").addObject().put("expectation_type", expectationType);
      if (expectedPlatformType != null) {
        expectation
            .putArray("expectation_expected_security_platform_types")
            .add(expectedPlatformType);
      }
      inject.setContent(content);
      Collector collector = CollectorFixture.createDefaultCollector("collector");
      collector.setSecurityPlatform(
          SecurityPlatformFixture.createDefault("platform", collectorPlatformType));
      if (declaredType != null) {
        collector.setSupportedExpectationTypes(
            new BaseInjectExpectation.EXPECTATION_TYPE[] {
              BaseInjectExpectation.EXPECTATION_TYPE.valueOf(declaredType)
            });
      }

      // -- ACT --
      List<HealthCheck> healthChecks =
          healthCheckUtils.runCollectorChecks(inject, List.of(collector));

      // -- ASSERT --
      assertEquals(expectError, !healthChecks.isEmpty());
    }
  }
}

package io.openaev.rest.exercise;

import static io.openaev.database.model.TenantSettingKeys.TENANT_SIMULATION_DASHBOARD;
import static io.openaev.database.specification.TeamSpecification.fromExercise;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.util.AssertionErrors.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.model.Tag;
import io.openaev.database.repository.*;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.injector_contract.ContractCardinality;
import io.openaev.injector_contract.fields.ContractSelect;
import io.openaev.rest.exercise.form.*;
import io.openaev.rest.inject.SimulationInjectApi;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.output.InjectOutput;
import io.openaev.rest.inject.service.InjectDuplicateService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import jakarta.annotation.Nullable;
import java.time.Instant;
import java.util.*;
import java.util.Set;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@AutoConfigureMockMvc
@TestInstance(PER_CLASS)
@Transactional
public class ExerciseApiTest extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private jakarta.persistence.EntityManager entityManager;
  @Autowired private AgentComposer agentComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private ExecutorFixture executorFixture;
  @MockitoSpyBean private InjectExpectationRepository injectExpectationRepository;

  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private TagRuleRepository tagRuleRepository;
  @Autowired private AssetGroupRepository assetGroupRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private CustomDashboardRepository customDashboardRepository;
  @Autowired private SettingRepository settingRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  private static final List<String> COMPOSER_EXERCISE_IDS = new ArrayList<>();
  private static final List<String> EXERCISE_IDS = new ArrayList<>();
  private static final List<String> USER_IDS = new ArrayList<>();
  private static final List<String> TEAM_IDS = new ArrayList<>();

  @DisplayName("Create simulation succeed with default dashboard")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void given_exercise_creation_should_set_default_custom_dashboard() throws Exception {
    // -- PREPARE --
    CustomDashboard defaultDashboard = new CustomDashboard();
    defaultDashboard.setName("Default scenario dashboard");
    defaultDashboard.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    CustomDashboard customDashboardSaved = customDashboardRepository.save(defaultDashboard);

    ExerciseInput exerciseInput = new ExerciseInput();
    String name = "My scenario";
    exerciseInput.setName(name);

    settingRepository.save(
        settingRepository
            .findByKeyAndTenantId(TENANT_SIMULATION_DASHBOARD.key(), Tenant.DEFAULT_TENANT_UUID)
            .map(
                s -> {
                  s.setValue(customDashboardSaved.getId());
                  return s;
                })
            .orElseGet(
                () -> {
                  Setting s =
                      new Setting(TENANT_SIMULATION_DASHBOARD.key(), customDashboardSaved.getId());
                  s.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
                  return s;
                }));

    // -- EXECUTE --
    String response =
        this.mvc
            .perform(
                post(EXERCISE_URI)
                    .content(asJsonString(exerciseInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.exercise_name").value(name))
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String newExerciseId = JsonPath.read(response, "$.exercise_id");
    Exercise newExercise = this.exerciseRepository.findById(newExerciseId).orElseThrow();
    assertEquals(customDashboardSaved.getId(), newExercise.getCustomDashboard().getId());
  }

  @DisplayName("Create exercise on the non-prefixed route")
  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void given_nonPrefixedRoute_should_createExerciseUnderDefaultTenant() throws Exception {
    // -- PREPARE --
    ExerciseInput exerciseInput = new ExerciseInput();
    exerciseInput.setName("My non-prefixed exercise");

    // -- EXECUTE --
    String response =
        this.mvc
            .perform(
                post(EXERCISE_URI)
                    .content(asJsonString(exerciseInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String newExerciseId = JsonPath.read(response, "$.exercise_id");
    Exercise newExercise = this.exerciseRepository.findById(newExerciseId).orElseThrow();
    assertEquals(Tenant.DEFAULT_TENANT_UUID, newExercise.getTenant().getId());
  }

  @DisplayName("Create chained exercise fails without enterprise edition")
  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  void given_chainedExerciseCreationWithoutEE_should_fail() throws Exception {
    // Arrange
    CreateExerciseInput exerciseInput = new CreateExerciseInput();
    exerciseInput.setName("My chained exercise");
    exerciseInput.setIsChaining(true);

    // Act & Assert
    this.mvc
        .perform(
            post(EXERCISE_URI)
                .content(asJsonString(exerciseInput))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
  }

  @Nested
  @DisplayName("Retrieving exercise informations")
  class RetrievingExercises {
    @Test
    @DisplayName("given a scored simulation should list it without its global score")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_scoredSimulation_should_listItWithoutGlobalScore() throws Exception {
      // Arrange
      ExerciseComposer.Composer exercise =
          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise());
      BaseInjectExpectation expectation =
          InjectExpectationFixture.createExpectationWithTypeAndStatus(
              BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
              BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
      expectation.setExercise(exercise.get());
      injectComposer
          .forInject(InjectFixture.getDefaultInject())
          .withExercise(exercise)
          .withExpectation(injectExpectationComposer.forExpectation(expectation))
          .persist();
      String exerciseId = exercise.get().getId();
      entityManager.flush();
      entityManager.clear();
      String scores = "$[?(@.exercise_id == '" + exerciseId + "')].exercise_global_score[*]";

      // Act & Assert
      mvc.perform(get(EXERCISE_URI))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[?(@.exercise_id == '" + exerciseId + "')]").isNotEmpty())
          .andExpect(jsonPath(scores).isEmpty());
      verify(injectExpectationRepository, never()).rawForComputeGlobalByExerciseIds(anySet());
      mvc.perform(
              post(EXERCISE_URI + "/search-by-id")
                  .content(asJsonString(Map.of("exercise_ids", List.of(exerciseId))))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(jsonPath(scores).isNotEmpty());
      verify(injectExpectationRepository).rawForComputeGlobalByExerciseIds(anySet());
    }

    @Test
    @DisplayName("Retrieving players by exercise")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void retrievingPlayersByExercise() throws Exception {
      // -- PREPARE --
      User userTom = userRepository.save(UserFixture.getUser("Tom", "TEST", "tom-test@fake.email"));
      User userBen = userRepository.save(UserFixture.getUser("Ben", "TEST", "ben-test@fake.email"));
      USER_IDS.addAll(Arrays.asList(userTom.getId(), userBen.getId()));
      Team teamA = teamRepository.save(TeamFixture.getTeam(userTom, "TeamA", false));
      Team teamB = teamRepository.save(TeamFixture.getTeam(userBen, "TeamB", false));
      TEAM_IDS.addAll(Arrays.asList(teamA.getId(), teamB.getId()));

      Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
      exercise.setTeams(Arrays.asList(teamA, teamB));
      Exercise exerciseSaved = exerciseRepository.save(exercise);
      EXERCISE_IDS.add(exerciseSaved.getId());

      ExerciseTeamUser exerciseTeamUser = new ExerciseTeamUser();
      exerciseTeamUser.setExercise(exerciseSaved);
      exerciseTeamUser.setTeam(teamA);
      exerciseTeamUser.setUser(userTom);
      ExerciseTeamUser exerciseTeamUser2 = new ExerciseTeamUser();
      exerciseTeamUser2.setExercise(exerciseSaved);
      exerciseTeamUser2.setTeam(teamB);
      exerciseTeamUser2.setUser(userBen);
      exerciseTeamUserRepository.saveAll(Arrays.asList(exerciseTeamUser, exerciseTeamUser2));

      mvc.perform(
              get(EXERCISE_URI + "/" + exerciseSaved.getId() + "/players")
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.length()").value(2))
          .andExpect(
              jsonPath("$[*].user_id")
                  .value(
                      org.hamcrest.Matchers.containsInAnyOrder(userTom.getId(), userBen.getId())));
    }

    @Test
    @DisplayName("Get global score for exercises")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void getGlobalScoreForExercises() throws Exception {
      Exercise exercise1 = ExerciseFixture.createDefaultCrisisExercise();
      Exercise exercise1Saved = exerciseRepository.save(exercise1);
      EXERCISE_IDS.add(exercise1Saved.getId());

      Exercise exercise2 = ExerciseFixture.createDefaultIncidentResponseExercise();
      Exercise exercise2Saved = exerciseRepository.save(exercise2);
      EXERCISE_IDS.add(exercise2Saved.getId());

      ExercisesGlobalScoresInput input =
          new ExercisesGlobalScoresInput(List.of(exercise1Saved.getId(), exercise2Saved.getId()));

      String response =
          mvc.perform(
                  post(EXERCISE_URI + "/global-scores")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals(
          "[]",
          JsonPath.read(response, "$.global_scores_by_exercise_ids." + exercise1Saved.getId())
              .toString());
      assertEquals(
          "[]",
          JsonPath.read(response, "$.global_scores_by_exercise_ids." + exercise2Saved.getId())
              .toString());
    }
  }

  @Test
  @DisplayName("Get scenario from exercise id")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void givenExerciseId_whenGettingScenarioFromExercise_thenReturnScenario() throws Exception {
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    Scenario scenarioSaved = scenarioRepository.save(scenario);

    Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
    exercise.setScenario(scenarioSaved);

    Exercise exerciseSaved = exerciseRepository.save(exercise);

    String response =
        mvc.perform(
                get(EXERCISE_URI + "/" + exerciseSaved.getId() + "/scenario")
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertEquals(scenarioSaved.getId(), JsonPath.read(response, "$.scenario_id"));
  }

  @DisplayName("Check if a rule applies when a rule is found")
  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  void checkIfRuleAppliesTest_WHEN_rule_found() throws Exception {
    this.tagRuleRepository.deleteAll();
    this.tagRepository.deleteAll();
    io.openaev.database.model.Tag tag2 = TagFixture.getTagNoId();
    tag2.setName("tag2");
    tag2 = this.tagRepository.save(tag2);

    AssetGroup assetGroup =
        assetGroupRepository.save(AssetGroupFixture.createDefaultAssetGroup("assetGroup"));
    TagRule tagRule = new TagRule();
    tagRule.setTag(tag2);
    tagRule.setAssetGroups(List.of(assetGroup));
    tagRule.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    this.tagRuleRepository.save(tagRule);

    Exercise exercise = this.exerciseRepository.save(ExerciseFixture.createDefaultCrisisExercise());

    CheckExerciseRulesInput input = new CheckExerciseRulesInput();
    input.setNewTags(List.of(tag2.getId()));
    String response =
        this.mvc
            .perform(
                post(EXERCISE_URI + "/" + exercise.getId() + "/check-rules")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertNotNull(response);
    assertEquals(true, JsonPath.read(response, "$.rules_found"));
  }

  @DisplayName("Check if a rule applies when no rule is found")
  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  void checkIfRuleAppliesTest_WHEN_no_rule_found() throws Exception {
    this.tagRuleRepository.deleteAll();
    this.tagRepository.deleteAll();
    Tag tag2 = TagFixture.getTagNoId();
    tag2.setName("tag2");
    tag2 = this.tagRepository.save(tag2);
    CheckExerciseRulesInput input = new CheckExerciseRulesInput();
    input.setNewTags(List.of(tag2.getId()));

    Exercise exercise = this.exerciseRepository.save(ExerciseFixture.createDefaultCrisisExercise());

    String response =
        this.mvc
            .perform(
                post(EXERCISE_URI + "/" + exercise.getId() + "/check-rules")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertNotNull(response);
    assertEquals(false, JsonPath.read(response, "$.rules_found"));
  }

  @Nested
  @DisplayName("Lock Exercise EE feature")
  @WithMockUser(withCapabilities = {Capability.MANAGE_ASSESSMENT})
  class LockExerciseEEFeature {

    private Exercise getExercise(@Nullable Executor executor) {
      Executor executorToRun = (executor == null) ? executorFixture.getDefaultExecutor() : executor;
      ExerciseComposer.Composer newExerciseComposer =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultAttackExercise(Instant.now()))
              .withInject(
                  injectComposer
                      .forInject(InjectFixture.getDefaultInject())
                      .withEndpoint(
                          endpointComposer
                              .forEndpoint(EndpointFixture.createEndpoint())
                              .withAgent(
                                  agentComposer.forAgent(
                                      AgentFixture.createDefaultAgentSession(executorToRun))))
                      .withInjectStatus(
                          injectStatusComposer.forInjectStatus(
                              InjectStatusFixture.createDraftInjectStatus())))
              .persist();
      COMPOSER_EXERCISE_IDS.add(newExerciseComposer.get().getId());
      return newExerciseComposer.get();
    }

    @Test
    @DisplayName("Throw license restricted error when launch exercise with Crowdstrike")
    @WithMockUser(
        withCapabilities = {Capability.LAUNCH_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void given_crowdstrike_should_not_launchExercise() throws Exception {
      Exercise exercise = getExercise(executorFixture.getTaniumExecutor());
      ExerciseUpdateStatusInput input = new ExerciseUpdateStatusInput();
      input.setStatus(ExerciseStatus.RUNNING);

      mvc.perform(
              put(EXERCISE_URI + "/" + exercise.getId() + "/status")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }

    @Test
    @DisplayName("Throw license restricted error when schedule exercise with Tanium")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void given_tanium_should_not_scheduleExercise() throws Exception {
      Exercise exercise = getExercise(executorFixture.getTaniumExecutor());
      ExerciseUpdateStartDateInput input = new ExerciseUpdateStartDateInput();

      mvc.perform(
              put(EXERCISE_URI + "/" + exercise.getId() + "/start-date")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }

    @Test
    @DisplayName("Throw license restricted error when schedule exercise with Sentinel One")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void given_sentinelone_should_not_scheduleExercise() throws Exception {
      Exercise exercise = getExercise(executorFixture.getSentineloneExecutor());
      ExerciseUpdateStartDateInput input = new ExerciseUpdateStartDateInput();

      mvc.perform(
              put(EXERCISE_URI + "/" + exercise.getId() + "/start-date")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }

    @Test
    @DisplayName("Launching an exercise stamps and surfaces the launching user")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true,
        userFirstName = "Ash",
        userLastName = "Ketchum",
        userMail = "ash.ketchum@unittests.invalid")
    void given_launchableExercise_should_returnLaunchedByUser() throws Exception {
      // Arrange
      Exercise exercise = getExercise(null);
      ExerciseUpdateStartDateInput input = new ExerciseUpdateStartDateInput();

      // Act
      mvc.perform(
              put(EXERCISE_URI + "/" + exercise.getId() + "/start-date")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert: the GET /exercises/{id} SimulationDetails resolves the launching user
      mvc.perform(
              get(EXERCISE_URI + "/" + exercise.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.exercise_launched_by_user.user_name").value("Ash Ketchum"))
          .andExpect(
              jsonPath("$.exercise_launched_by_user.user_email")
                  .value("ash.ketchum@unittests.invalid"));
    }

    @Test
    @DisplayName("Throw license restricted error when add Tanium on scheduled scenario")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void given_taniumAsset_should_not_beAddedToScheduledExercise() throws Exception {
      Exercise exercise = getExercise(null);

      // Create endpoint with tanium agent
      Asset assetToAdd =
          endpointComposer
              .forEndpoint(EndpointFixture.createEndpoint())
              .withAgent(
                  agentComposer.forAgent(
                      AgentFixture.createDefaultAgentSession(executorFixture.getTaniumExecutor())))
              .persist()
              .get();

      InjectInput input = new InjectInput();
      input.setTitle(exercise.getInjects().getFirst().getTitle());
      input.setAssets(List.of(assetToAdd.getId()));

      mvc.perform(
              put("/api/injects/"
                      + exercise.getId()
                      + "/"
                      + exercise.getInjects().getFirst().getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }
  }

  @Test
  @DisplayName("Should enable all users of newly added teams when replacing exercise teams")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  void replacingTeamsShouldEnableNewTeamUsers() throws Exception {
    // -- PREPARE --
    User userTom = userRepository.save(UserFixture.getUser("Tom", "TEST", "tom-test@fake.email"));
    User userBen = userRepository.save(UserFixture.getUser("Ben", "TEST", "ben-test@fake.email"));
    USER_IDS.addAll(Arrays.asList(userTom.getId(), userBen.getId()));

    Team teamA = TeamFixture.getTeam(userTom, "TeamA", false);
    teamA.setUsers(List.of(userTom));
    teamA = teamRepository.save(teamA);
    Team teamB = TeamFixture.getTeam(userBen, "TeamB", false);
    teamB.setUsers(List.of(userBen));
    teamB = teamRepository.save(teamB);
    // Players of a team are members of the team's tenant.
    tenantIsolationHelper.attachUserToTenant(userTom.getId(), teamA.getTenant().getId());
    tenantIsolationHelper.attachUserToTenant(userBen.getId(), teamB.getTenant().getId());

    TEAM_IDS.addAll(Arrays.asList(teamA.getId(), teamB.getId()));

    Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
    exercise.setTeams(Collections.singletonList(teamA));
    Exercise exerciseSaved = exerciseRepository.save(exercise);
    EXERCISE_IDS.add(exerciseSaved.getId());

    // -- ACT --
    List<String> newTeamIds = Arrays.asList(teamA.getId(), teamB.getId());
    ExerciseUpdateTeamsInput input = new ExerciseUpdateTeamsInput();
    input.setTeamIds(newTeamIds);

    mvc.perform(
            put(EXERCISE_URI + "/" + exerciseSaved.getId() + "/teams/replace")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(input))
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isOk());

    // -- ASSERT --
    List<ExerciseTeamUser> links = exerciseTeamUserRepository.findAll();

    ExerciseTeamUser link = links.getFirst();
    assertEquals(exerciseSaved.getId(), link.getExercise().getId());
    assertEquals(teamB.getId(), link.getTeam().getId());
    assertEquals(userBen.getId(), link.getUser().getId());
  }

  @Nested
  @Transactional
  @DisplayName("replaceTeams - scoped cleanup and no cross-exercise side effects")
  @WithMockUser(withCapabilities = {Capability.MANAGE_ASSESSMENT})
  class ReplaceTeamsIntegration {

    @Test
    @DisplayName(
        "Deselecting a team should remove its exercise-team-user links only for that exercise")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void deselectedTeamShouldRemoveLinksOnlyForCurrentExercise() throws Exception {
      // -- PREPARE --
      User userTom = userRepository.save(UserFixture.getUser("Tom", "RT1", "tom-rt1@fake.email"));
      USER_IDS.add(userTom.getId());

      Team sharedTeam = TeamFixture.getEmptyTeam();
      sharedTeam.setName("SharedTeam-RT1");
      sharedTeam.setUsers(List.of(userTom));
      teamRepository.save(sharedTeam);
      TEAM_IDS.add(sharedTeam.getId());

      // exerciseA
      Exercise exerciseA = ExerciseFixture.createDefaultCrisisExercise();
      exerciseA.setTeams(List.of(sharedTeam));
      Exercise exerciseASaved = exerciseRepository.save(exerciseA);
      EXERCISE_IDS.add(exerciseASaved.getId());

      ExerciseTeamUser linkA = new ExerciseTeamUser();
      linkA.setExercise(exerciseASaved);
      linkA.setTeam(sharedTeam);
      linkA.setUser(userTom);
      exerciseTeamUserRepository.save(linkA);

      // exerciseB
      Exercise exerciseB = ExerciseFixture.createDefaultCrisisExercise();
      exerciseB.setTeams(List.of(sharedTeam));
      Exercise exerciseBSaved = exerciseRepository.save(exerciseB);
      EXERCISE_IDS.add(exerciseBSaved.getId());

      ExerciseTeamUser linkB = new ExerciseTeamUser();
      linkB.setExercise(exerciseBSaved);
      linkB.setTeam(sharedTeam);
      linkB.setUser(userTom);
      exerciseTeamUserRepository.save(linkB);

      // -- ACT : We remove sharedTeam from exerciseA --
      ExerciseUpdateTeamsInput input = new ExerciseUpdateTeamsInput();
      input.setTeamIds(List.of());

      mvc.perform(
              put(EXERCISE_URI + "/" + exerciseASaved.getId() + "/teams/replace")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(objectMapper.writeValueAsString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- ASSERT --
      // The link of exerciseA must have been deleted
      assertTrue(
          exerciseTeamUserRepository.rawByExerciseIds(List.of(exerciseASaved.getId())).isEmpty(),
          "The link exercise-team-user of exerciseA should have been deleted");

      // The link of exerciseB must still exist
      var linksB = exerciseTeamUserRepository.rawByExerciseIds(List.of(exerciseBSaved.getId()));
      assertEquals(1, linksB.size(), "The link exercise-team-user of exerciseB should be intact");
      assertEquals(sharedTeam.getId(), linksB.getFirst().getTeam_id());

      // exerciseA should not have any team anymore
      List<Team> exerciseATeams = teamRepository.findAll(fromExercise(exerciseASaved.getId()));
      assertTrue(exerciseATeams.isEmpty());

      // exerciseB should still have sharedTeam in its team list
      List<Team> exerciseBTeams = teamRepository.findAll(fromExercise(exerciseBSaved.getId()));
      assertEquals(1, exerciseBTeams.size());
      assertEquals(sharedTeam.getId(), exerciseBTeams.getFirst().getId());
    }

    @Test
    @DisplayName("Replacing teams should update the exercise team list in database")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void replacingTeamsShouldPersistNewTeamListInDatabase() throws Exception {
      // -- PREPARE --
      Team teamToRemove = TeamFixture.getEmptyTeam();
      teamToRemove.setName("TeamToRemove-RT3");
      teamRepository.save(teamToRemove);
      TEAM_IDS.add(teamToRemove.getId());

      Team teamToKeep = TeamFixture.getEmptyTeam();
      teamToKeep.setName("TeamToKeep-RT3");
      teamRepository.save(teamToKeep);
      TEAM_IDS.add(teamToKeep.getId());

      Team teamToAdd = TeamFixture.getEmptyTeam();
      teamToAdd.setName("TeamToAdd-RT3");
      teamRepository.save(teamToAdd);
      TEAM_IDS.add(teamToAdd.getId());

      Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
      exercise.setTeams(List.of(teamToRemove, teamToKeep));
      Exercise exerciseSaved = exerciseRepository.save(exercise);
      EXERCISE_IDS.add(exerciseSaved.getId());

      ExerciseUpdateTeamsInput input = new ExerciseUpdateTeamsInput();
      input.setTeamIds(List.of(teamToKeep.getId(), teamToAdd.getId()));

      // -- ACT --
      mvc.perform(
              put(EXERCISE_URI + "/" + exerciseSaved.getId() + "/teams/replace")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(objectMapper.writeValueAsString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- ASSERT --
      List<String> teamIds =
          teamRepository.findAll(fromExercise(exerciseSaved.getId())).stream()
              .map(Team::getId)
              .toList();

      assertEquals(2, teamIds.size());
      assertTrue(teamIds.contains(teamToKeep.getId()), "teamToKeep should still be present.");
      assertTrue(teamIds.contains(teamToAdd.getId()), "teamToAdd should be present");
      assertFalse(teamIds.contains(teamToRemove.getId()), "teamToRemove should have been removed");
    }
  }

  @Nested
  @DisplayName("Delete simulation")
  @WithMockUser(withCapabilities = {Capability.DELETE_ASSESSMENT, Capability.MANAGE_ASSESSMENT})
  class DeleteSimulation {

    @Test
    @DisplayName("Should delete exercise and cascade related data")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_existingExercise_should_deleteExerciseAndCascadeRelatedData() throws Exception {
      // Arrange
      User user = userRepository.save(UserFixture.getUser("Del", "USER", "del-user@fake.email"));
      USER_IDS.add(user.getId());

      Team team = teamRepository.save(TeamFixture.getTeam(user, "DelTeam", false));
      TEAM_IDS.add(team.getId());

      Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
      exercise.setTeams(List.of(team));
      exercise.setReplyTos(List.of("reply@test.com"));
      Exercise exerciseSaved = exerciseRepository.save(exercise);
      EXERCISE_IDS.add(exerciseSaved.getId());

      ExerciseTeamUser exerciseTeamUser = new ExerciseTeamUser();
      exerciseTeamUser.setExercise(exerciseSaved);
      exerciseTeamUser.setTeam(team);
      exerciseTeamUser.setUser(user);
      exerciseTeamUserRepository.save(exerciseTeamUser);

      entityManager.flush();
      entityManager.clear();

      // Act
      mvc.perform(delete(EXERCISE_URI + "/" + exerciseSaved.getId()).with(csrf()))
          .andExpect(status().is2xxSuccessful());

      entityManager.flush();
      entityManager.clear();

      // Assert
      assertFalse(
          exerciseRepository.findById(exerciseSaved.getId()).isPresent(),
          "Exercise should be deleted");
      assertTrue(
          exerciseTeamUserRepository.rawByExerciseIds(List.of(exerciseSaved.getId())).isEmpty(),
          "Exercise team users should be cascade-deleted");
    }

    @Test
    @DisplayName("Should return 404 when exercise does not exist")
    @WithMockUser(
        withCapabilities = {Capability.DELETE_ASSESSMENT, Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    void given_nonExistentExercise_should_returnNotFound() throws Exception {
      // Arrange
      String nonExistentId = UUID.randomUUID().toString();

      // Act & Assert
      mvc.perform(delete(EXERCISE_URI + "/" + nonExistentId).with(csrf()))
          .andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Inject check")
  @WithMockUser(isAdmin = true)
  @Transactional
  class SimulationInjectCheck {

    @Autowired private SimulationInjectApi simulationInjectApi;
    @Autowired private ExerciseRepository exerciseRepository;
    @Autowired private InjectService injectService;
    @Autowired private InjectDuplicateService injectDuplicateService;
    @Autowired private InjectMapper injectMapper;
    @Autowired private InjectRepository injectRepository;
    @Autowired private InjectorContractRepository injectorContractRepository;

    private Exercise exercise;
    private String exerciseId;
    private String validInjectorContractId;

    @BeforeEach
    void setUp() throws JsonProcessingException {
      exercise =
          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()).persist().get();
      exerciseId = exercise.getId();

      ContractSelect obfuscatorSelect =
          new ContractSelect("obfuscator", "Obfuscators", ContractCardinality.One);
      obfuscatorSelect.setChoices(Map.of("plain-text", "plain-text", "base64", "base64"));
      Injector i = InjectorFixture.createDefaultPayloadInjector();
      i.setDependencies(new ExternalServiceDependency[] {ExternalServiceDependency.NUCLEI});
      InjectorContract icf =
          InjectorContractFixture.createPayloadInjectorContractWithFieldsContent(
              i, null, List.of(obfuscatorSelect));
      InjectorContract ic = injectorContractComposer.forInjectorContract(icf).persist().get();
      // On récupère un InjectorContract réellement présent en base (EMAIL_DEFAULT est enregistré au
      // démarrage)
      validInjectorContractId =
          injectorContractRepository
              .findById(ic.getId())
              .map(InjectorContract::getId)
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          " injector contract not found in DB — check test data initialization"));
    }

    @Test
    @DisplayName(
        "createInjectForExercise: should return InjectOutput with inject_id and inject_checks")
    void createInjectForExercise_shouldReturnInjectOutputWithChecks() {
      // -- PREPARE --
      InjectInput input = new InjectInput();
      input.setTitle("Test inject");
      input.setInjectorContract(validInjectorContractId);
      input.setDependsDuration(0L);

      // -- EXECUTE --
      InjectOutput result =
          simulationInjectApi.createInjectForExercise(
              TxCtx.forTenant(exercise.getTenant().getId()), exerciseId, input);

      // -- ASSERT --
      assertNotNull(result, "La réponse ne doit pas être null");
      assertNotNull(result.getId(), "inject_id ne doit pas être null");
      // Sans teams/assets/contenu, l'inject ne peut pas être ready
      assertFalse(result.isReady(), "L'inject sans contenu complet ne doit pas être ready");
      assertTrue(injectRepository.existsById(result.getId()));
    }

    @Test
    @DisplayName("createInjectForExercise: inject_checks should reflect missing content")
    void createInjectForExercise_checksShouldReflectMissingContent() {
      // -- PREPARE --
      InjectInput input = new InjectInput();
      input.setTitle("Inject with missing content");
      input.setInjectorContract(validInjectorContractId);
      input.setDependsDuration(0L);

      // -- EXECUTE --
      InjectOutput result =
          simulationInjectApi.createInjectForExercise(
              TxCtx.forTenant(exercise.getTenant().getId()), exerciseId, input);

      // -- ASSERT --
      assertNotNull(result);
      assertFalse(result.isReady(), "Un inject sans teams/assets/contenu ne doit pas être ready");
    }

    @Test
    @DisplayName(
        "duplicateInjectForExercise: should return InjectOutput with new inject_id and inject_checks")
    void duplicateInjectForExercise_shouldReturnInjectOutputWithChecks() {
      // -- PREPARE --
      InjectInput input = new InjectInput();
      input.setTitle("Original inject");
      input.setInjectorContract(validInjectorContractId);
      input.setDependsDuration(0L);

      InjectOutput original =
          simulationInjectApi.createInjectForExercise(
              TxCtx.forTenant(exercise.getTenant().getId()), exerciseId, input);
      String originalInjectId = original.getId();

      // -- EXECUTE --
      InjectOutput result =
          simulationInjectApi.duplicateInjectForExercise(
              TxCtx.forTenant(exercise.getTenant().getId()), exerciseId, originalInjectId);

      // -- ASSERT --
      assertNotNull(result, "La réponse ne doit pas être null");
      assertNotNull(result.getId(), "inject_id ne doit pas être null");
      assertNotEquals("", originalInjectId, result.getId());
      assertFalse(result.isReady());
      assertTrue(
          result.getTitle().contains("duplicate"),
          "Le titre de l'inject dupliqué doit contenir 'Duplicate'");
      assertTrue(injectRepository.existsById(result.getId()));
    }
  }

  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_ASSESSMENT,
        Capability.ACCESS_ASSESSMENT,
        Capability.DELETE_ASSESSMENT
      })
  class TenantIsolation {

    @Test
    @DisplayName("Exercise created in tenant X should NOT be readable from tenant Y")
    void given_exerciseInTenantX_should_notBeReadableFromTenantY() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_ASSESSMENT));

      // Seeded directly (native insert), not through the create endpoint: creating under tenant
      // X's path would set the tenant scope (TxCtx) to X on this test's wrapping transaction, and
      // the read call below sets it to Y - the aspect refuses a scope change within one
      // transaction (see TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String exerciseId = seedExerciseInTenant(tenantX, "Isolation Test Exercise");

      // -------- Act — read from tenant Y (expect 404) --------
      int responseStatus =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/exercises/" + exerciseId)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName("Exercise created in tenant X should be readable from tenant X")
    void given_exerciseInTenantX_should_beReadableFromTenantX() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));

      CreateExerciseInput input = new CreateExerciseInput();
      input.setName("Same Tenant Exercise");

      String createResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantX.getId() + "/exercises")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String exerciseId = JsonPath.read(createResponse, "$.exercise_id");

      // -------- Act & Assert — read from same tenant should succeed --------
      mvc.perform(
              get("/api/tenants/" + tenantX.getId() + "/exercises/" + exerciseId)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.exercise_name").value("Same Tenant Exercise"));
    }

    @Test
    @DisplayName("Exercise created in tenant X should NOT be updatable from tenant Y")
    void given_exerciseInTenantX_should_notBeUpdatableFromTenantY() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));

      // Seeded directly (native insert): creating under tenant X's path via the API would set the
      // tenant scope (TxCtx) to X on this test's wrapping transaction, and the update call below
      // sets it to Y - the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String exerciseId = seedExerciseInTenant(tenantX, "Update Isolation Test Exercise");

      // -------- Act — update from tenant Y --------
      UpdateExerciseInput updateInput = new UpdateExerciseInput();
      updateInput.setName("Hijacked Name");

      int responseStatus =
          mvc.perform(
                  put("/api/tenants/" + tenantY.getId() + "/exercises/" + exerciseId)
                      .content(asJsonString(updateInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName("Exercise created in tenant X should NOT be deletable from tenant Y")
    void given_exerciseInTenantX_should_notBeDeletableFromTenantY() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.DELETE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));

      // Seeded directly (native insert): creating under tenant X's path via the API would set the
      // tenant scope (TxCtx) to X on this test's wrapping transaction, and the delete call below
      // sets it to Y - the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String exerciseId = seedExerciseInTenant(tenantX, "Delete Isolation Test Exercise");

      // -------- Act — delete from tenant Y --------
      int responseStatus =
          mvc.perform(
                  delete("/api/tenants/" + tenantY.getId() + "/exercises/" + exerciseId)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName("Exercise results in tenant X should NOT be accessible from tenant Y")
    void given_exerciseInTenantX_should_notReturnResultsFromTenantY() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_ASSESSMENT));

      // Seeded directly (native insert): creating under tenant X's path via the API would set the
      // tenant scope (TxCtx) to X on this test's wrapping transaction, and the results call below
      // sets it to Y - the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String exerciseId = seedExerciseInTenant(tenantX, "Results Isolation Test Exercise");

      // -------- Act — get results from tenant Y (expect 404) --------
      int responseStatus =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/exercises/" + exerciseId + "/results")
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName(
        "Enabling team players in exercise from tenant X should fail with team from tenant Y")
    void given_teamInTenantY_should_notEnablePlayersInExerciseFromTenantX() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));

      // Create exercise in tenant X
      CreateExerciseInput exerciseInput = new CreateExerciseInput();
      exerciseInput.setName("TeamPlayer Isolation Exercise");

      String exerciseResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantX.getId() + "/exercises")
                      .content(asJsonString(exerciseInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String exerciseId = JsonPath.read(exerciseResponse, "$.exercise_id");

      // Create team in tenant Y - seeded directly (native insert), not through the create
      // endpoint: creating under tenant X's path already set the tenant scope (TxCtx) to X on
      // this test's wrapping transaction, and createTeam under tenant Y would try to change it -
      // the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String teamId = UUID.randomUUID().toString();
      entityManager
          .createNativeQuery(
              "INSERT INTO teams (team_id, team_name, tenant_id)"
                  + " VALUES (:id, :name, CAST(:tenant AS uuid))")
          .setParameter("id", teamId)
          .setParameter("name", "CrossTenant Team")
          .setParameter("tenant", tenantY.getId())
          .executeUpdate();

      entityManager.flush();
      entityManager.clear();

      // -------- Act — enable team players from tenant X using team from tenant Y --------
      ExerciseTeamPlayersEnableInput playersInput = new ExerciseTeamPlayersEnableInput();
      playersInput.setPlayersIds(List.of());

      int responseStatus =
          mvc.perform(
                  put("/api/tenants/"
                          + tenantX.getId()
                          + "/exercises/"
                          + exerciseId
                          + "/teams/"
                          + teamId
                          + "/players/enable")
                      .content(asJsonString(playersInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert — team from another tenant should not be found --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName(
        "Adding team players in exercise from tenant X should fail with team from tenant Y")
    void given_teamInTenantY_should_notAddPlayersInExerciseFromTenantX() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));

      // Create exercise in tenant X
      CreateExerciseInput exerciseInput = new CreateExerciseInput();
      exerciseInput.setName("AddPlayer Isolation Exercise");

      String exerciseResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantX.getId() + "/exercises")
                      .content(asJsonString(exerciseInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String exerciseId = JsonPath.read(exerciseResponse, "$.exercise_id");

      // Create team in tenant Y - seeded directly (native insert), not through the create
      // endpoint: creating under tenant X's path already set the tenant scope (TxCtx) to X on
      // this test's wrapping transaction, and createTeam under tenant Y would try to change it -
      // the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String teamId = UUID.randomUUID().toString();
      entityManager
          .createNativeQuery(
              "INSERT INTO teams (team_id, team_name, tenant_id)"
                  + " VALUES (:id, :name, CAST(:tenant AS uuid))")
          .setParameter("id", teamId)
          .setParameter("name", "CrossTenant AddTeam")
          .setParameter("tenant", tenantY.getId())
          .executeUpdate();

      entityManager.flush();
      entityManager.clear();

      // -------- Act — add players from tenant X using team from tenant Y --------
      ExerciseTeamPlayersEnableInput playersInput = new ExerciseTeamPlayersEnableInput();
      playersInput.setPlayersIds(List.of());

      int responseStatus =
          mvc.perform(
                  put("/api/tenants/"
                          + tenantX.getId()
                          + "/exercises/"
                          + exerciseId
                          + "/teams/"
                          + teamId
                          + "/players/add")
                      .content(asJsonString(playersInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert — team from another tenant should not be found --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName(
        "Removing team players in exercise from tenant X should fail with team from tenant Y")
    void given_teamInTenantY_should_notRemovePlayersInExerciseFromTenantX() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.MANAGE_TEAMS_AND_PLAYERS,
                  Capability.ACCESS_TEAMS_AND_PLAYERS));

      // Create exercise in tenant X
      CreateExerciseInput exerciseInput = new CreateExerciseInput();
      exerciseInput.setName("RemovePlayer Isolation Exercise");

      String exerciseResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantX.getId() + "/exercises")
                      .content(asJsonString(exerciseInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String exerciseId = JsonPath.read(exerciseResponse, "$.exercise_id");

      // Create team in tenant Y - seeded directly (native insert), not through the create
      // endpoint: creating under tenant X's path already set the tenant scope (TxCtx) to X on
      // this test's wrapping transaction, and createTeam under tenant Y would try to change it -
      // the aspect refuses a scope change within one transaction (see
      // TenantScopeTransactionAspect). Seeding bypasses that entirely.
      String teamId = UUID.randomUUID().toString();
      entityManager
          .createNativeQuery(
              "INSERT INTO teams (team_id, team_name, tenant_id)"
                  + " VALUES (:id, :name, CAST(:tenant AS uuid))")
          .setParameter("id", teamId)
          .setParameter("name", "CrossTenant RemoveTeam")
          .setParameter("tenant", tenantY.getId())
          .executeUpdate();

      entityManager.flush();
      entityManager.clear();

      // -------- Act — remove players from tenant X using team from tenant Y --------
      ExerciseTeamPlayersEnableInput playersInput = new ExerciseTeamPlayersEnableInput();
      playersInput.setPlayersIds(List.of());

      int responseStatus =
          mvc.perform(
                  put("/api/tenants/"
                          + tenantX.getId()
                          + "/exercises/"
                          + exerciseId
                          + "/teams/"
                          + teamId
                          + "/players/remove")
                      .content(asJsonString(playersInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert — team from another tenant should not be found --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    /**
     * Seeds an exercise directly via native insert instead of the create endpoint: creating through
     * the API sets the tenant scope (TxCtx) on this test's wrapping transaction, which conflicts
     * with a subsequent call scoped to a different tenant within the same test (see
     * TenantScopeTransactionAspect).
     */
    private String seedExerciseInTenant(Tenant tenant, String name) {
      String exerciseId = UUID.randomUUID().toString();
      entityManager
          .createNativeQuery(
              "INSERT INTO exercises (exercise_id, exercise_name, exercise_status, tenant_id)"
                  + " VALUES (:id, :name, :status, CAST(:tenant AS uuid))")
          .setParameter("id", exerciseId)
          .setParameter("name", name)
          .setParameter("status", ExerciseStatus.SCHEDULED.name())
          .setParameter("tenant", tenant.getId())
          .executeUpdate();
      entityManager.flush();
      entityManager.clear();
      return exerciseId;
    }
  }
}

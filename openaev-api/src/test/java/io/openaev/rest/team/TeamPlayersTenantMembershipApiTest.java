package io.openaev.rest.team;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.rest.exercise.form.ExerciseTeamPlayersEnableInput;
import io.openaev.rest.exercise.form.ScenarioTeamPlayersEnableInput;
import io.openaev.rest.team.form.UpdateUsersTeamInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A team, a simulation or a scenario takes the players who are members of its tenant: a user who is
 * a member of another tenant only is not linked, on the route that sets the players of a team and
 * on the routes that add or enable players of a simulation or a scenario. The links are read by SQL
 * on the rows, never from the status.
 *
 * <p>The fixtures are written in the test transaction, which is committed and left before the
 * request: the request answers a non-2xx status on the enable routes, and the rule does not depend
 * on the transaction of the test. The tenants the test creates are removed in {@link #cleanup}.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Players of a team, a simulation or a scenario are members of its tenant")
public class TeamPlayersTenantMembershipApiTest extends IntegrationTest {

  /** Both forms of every route: the tenant is in the path, or the caller's only tenant. */
  private enum Route {
    TENANT_PREFIXED,
    CALLER_TENANT
  }

  private record Answer(int status, String body) {}

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private UserComposer userComposer;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ScenarioRepository scenarioRepository;

  private final List<String> seededUsers = new ArrayList<>();
  private String tenantA;
  private String tenantB;
  private Team team;
  private Exercise exercise;
  private Scenario scenario;
  private String memberOfA;
  private String memberOfB;

  /**
   * The caller is an administrator whose only tenant is A. B is another tenant. The team, the
   * simulation and the scenario belong to A; one user is a member of A, one of B only.
   */
  @BeforeEach
  void setUp() throws Exception {
    tenantA = tenantIsolationHelper.createTenantWithCurrentUser("members-a").getId();
    tenantB = tenantIsolationHelper.createTenant("members-b").getId();
    Team newTeam = TeamFixture.getEmptyTeam();
    newTeam.setTenant(new Tenant(tenantA));
    Exercise newExercise = ExerciseFixture.createDefaultExercise();
    newExercise.setTenant(new Tenant(tenantA));
    Scenario newScenario = ScenarioFixture.createDefaultCrisisScenario();
    newScenario.setTenant(new Tenant(tenantA));
    team = teamRepository.save(newTeam);
    exercise = exerciseRepository.save(newExercise);
    scenario = scenarioRepository.save(newScenario);
    memberOfA = playerOf(tenantA);
    memberOfB = playerOf(tenantB);
    entityManager.flush();
    entityManager.clear();
  }

  /**
   * Every block runs, whatever an earlier one did: a failing cleanup must not leave rows for the
   * next test. The first failure is rethrown at the end.
   */
  @AfterEach
  void cleanup() {
    List<Throwable> failures = new ArrayList<>();
    for (String userId : seededUsers) {
      attempt(failures, () -> jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", userId));
      attempt(failures, () -> jdbc.update("DELETE FROM users_teams WHERE user_id = ?", userId));
      attempt(
          failures,
          () -> jdbc.update("DELETE FROM exercises_teams_users WHERE user_id = ?", userId));
      attempt(
          failures,
          () -> jdbc.update("DELETE FROM scenarios_teams_users WHERE user_id = ?", userId));
      attempt(failures, () -> jdbc.update("DELETE FROM users WHERE user_id = ?", userId));
    }
    attempt(failures, () -> tenantIsolationHelper.deleteCommittedTenants(tenantA, tenantB));
    seededUsers.clear();
    if (!failures.isEmpty()) {
      RuntimeException first = new RuntimeException("cleanup failed", failures.getFirst());
      failures.stream().skip(1).forEach(first::addSuppressed);
      throw first;
    }
  }

  private static void attempt(List<Throwable> failures, Runnable block) {
    try {
      block.run();
    } catch (RuntimeException e) {
      failures.add(e);
    }
  }

  private String playerOf(String tenantId) {
    User player = userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
    seededUsers.add(player.getId());
    tenantIsolationHelper.attachUserToTenant(player.getId(), tenantId);
    return player.getId();
  }

  /** Commits what the test wrote and ends the test transaction, so the request has none around. */
  private void leaveTheTestTransaction() {
    entityManager.flush();
    entityManager.clear();
    TestTransaction.flagForCommit();
    TestTransaction.end();
  }

  // -- TEAM, set the players --

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("The players of a team do not include a user who is not a member of its tenant")
  void given_userOfOtherTenant_should_notBeLinkedToTeam(Route route) throws Exception {
    leaveTheTestTransaction();
    String unknownId = UUID.randomUUID().toString();
    Answer unknown = setTeamPlayers(route, unknownId);

    Answer answer = setTeamPlayers(route, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the team of tenant A")
        .isZero();
    softly
        .assertThat(answer.status())
        .as("status, as for an unknown id")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("The players of a team are linked for the members of its tenant only")
  void given_memberAndUserOfOtherTenant_should_linkOnlyTheMemberToTeam(Route route)
      throws Exception {
    leaveTheTestTransaction();

    Answer answer = setTeamPlayers(route, memberOfA, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the team of tenant A")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the team of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("The players of a team drop a player who has left its tenant")
  void given_playerWhoLeftTheTenant_should_beDroppedWhenTheTeamIsUpdated(Route route)
      throws Exception {
    // The player is linked to the team and active in a simulation team, and is not a member of A.
    String leaver = playerOf(tenantB);
    jdbc.update("INSERT INTO users_teams (team_id, user_id) VALUES (?, ?)", team.getId(), leaver);
    jdbc.update(
        "INSERT INTO exercises_teams_users (exercise_id, team_id, user_id) VALUES (?, ?, ?)",
        exercise.getId(),
        team.getId(),
        leaver);
    leaveTheTestTransaction();
    assertThat(rows("users_teams", "team_id", team.getId(), "user_id", leaver))
        .as("the player is linked to the team before the update")
        .isEqualTo(1);

    Answer answer = setTeamPlayers(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", leaver))
        .as("link row of the player who is not a member of tenant A to the team")
        .isZero();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", leaver))
        .as("link row of the player who is not a member of tenant A to the simulation team")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the team")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("The players of a team include a member of its tenant")
  void given_memberOfTenant_should_beLinkedToTeam(Route route) throws Exception {
    leaveTheTestTransaction();

    Answer answer = setTeamPlayers(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the team of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- SIMULATION, add the players of a team --

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation does not add a user who is not a member of its tenant")
  void given_userOfOtherTenant_should_notBeAddedToSimulationTeam(Route route) throws Exception {
    leaveTheTestTransaction();
    Answer unknown = addToSimulation(route, UUID.randomUUID().toString());

    Answer answer = addToSimulation(route, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the team of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the simulation of tenant A")
        .isZero();
    softly
        .assertThat(answer.status())
        .as("status, as for an unknown id")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation adds a member of its tenant")
  void given_memberOfTenant_should_beAddedToSimulationTeam(Route route) throws Exception {
    leaveTheTestTransaction();

    Answer answer = addToSimulation(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the simulation of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- SIMULATION, enable the players of a team --

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation does not enable a user who is not a member of its tenant")
  void given_userOfOtherTenant_should_notBeEnabledOnSimulationTeam(Route route) throws Exception {
    leaveTheTestTransaction();
    Answer unknown = enableOnSimulation(route, UUID.randomUUID().toString());

    Answer answer = enableOnSimulation(route, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the simulation of tenant A")
        .isZero();
    softly.assertThat(answer.status()).as("status").isEqualTo(404);
    softly
        .assertThat(answer.status())
        .as("status, as for an unknown id")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation enables none of a list that holds a user who is not a member")
  void given_memberAndUserOfOtherTenant_should_notEnableAnyOnSimulationTeam(Route route)
      throws Exception {
    leaveTheTestTransaction();

    Answer answer = enableOnSimulation(route, memberOfA, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the simulation of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the simulation of tenant A")
        .isZero();
    softly.assertThat(answer.status()).as("status").isEqualTo(404);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation enables a member of its tenant")
  void given_memberOfTenant_should_beEnabledOnSimulationTeam(Route route) throws Exception {
    leaveTheTestTransaction();

    Answer answer = enableOnSimulation(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the simulation of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- SCENARIO, add the players of a team --

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario does not add a user who is not a member of its tenant")
  void given_userOfOtherTenant_should_notBeAddedToScenarioTeam(Route route) throws Exception {
    leaveTheTestTransaction();
    Answer unknown = addToScenario(route, UUID.randomUUID().toString());

    Answer answer = addToScenario(route, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(rows("users_teams", "team_id", team.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the team of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the scenario of tenant A")
        .isZero();
    softly
        .assertThat(answer.status())
        .as("status, as for an unknown id")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario adds a member of its tenant")
  void given_memberOfTenant_should_beAddedToScenarioTeam(Route route) throws Exception {
    leaveTheTestTransaction();

    Answer answer = addToScenario(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the scenario of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- SCENARIO, enable the players of a team --

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario does not enable a user who is not a member of its tenant")
  void given_userOfOtherTenant_should_notBeEnabledOnScenarioTeam(Route route) throws Exception {
    leaveTheTestTransaction();
    Answer unknown = enableOnScenario(route, UUID.randomUUID().toString());

    Answer answer = enableOnScenario(route, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the scenario of tenant A")
        .isZero();
    softly.assertThat(answer.status()).as("status").isEqualTo(404);
    softly
        .assertThat(answer.status())
        .as("status, as for an unknown id")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario enables none of a list that holds a user who is not a member")
  void given_memberAndUserOfOtherTenant_should_notEnableAnyOnScenarioTeam(Route route)
      throws Exception {
    leaveTheTestTransaction();

    Answer answer = enableOnScenario(route, memberOfA, memberOfB);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the scenario of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the scenario of tenant A")
        .isZero();
    softly.assertThat(answer.status()).as("status").isEqualTo(404);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(Route.class)
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario enables a member of its tenant")
  void given_memberOfTenant_should_beEnabledOnScenarioTeam(Route route) throws Exception {
    leaveTheTestTransaction();

    Answer answer = enableOnScenario(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the scenario of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- PARENT TENANT, a caller who works in tenants A and B --

  /** The caller also works in tenant B, so the request scope spans A and B. */
  private void callerWorksInBothTenants() {
    tenantIsolationHelper.attachCurrentUserToTenant(tenantB);
  }

  private String teamOfTenantB() {
    Team newTeam = TeamFixture.getEmptyTeam();
    newTeam.setTenant(new Tenant(tenantB));
    return teamRepository.save(newTeam).getId();
  }

  /** The rows the rule is about exist: the team is tenant B's, and its player belongs to B only. */
  private void assertFixturesOfBothTenants(String teamOfB) {
    entityManager.flush();
    assertThat(
            jdbc.queryForObject(
                "SELECT tenant_id FROM teams WHERE team_id = ?", String.class, teamOfB))
        .as("tenant of the team")
        .isEqualTo(tenantB);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM users_tenants WHERE user_id = ? AND tenant_id = ?",
                Integer.class,
                memberOfB,
                tenantB))
        .as("membership of the user of tenant B in tenant B")
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM users_tenants WHERE user_id = ? AND tenant_id = ?",
                Integer.class,
                memberOfB,
                tenantA))
        .as("membership of the user of tenant B in tenant A")
        .isZero();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation adds the players of a team of its own tenant only")
  void given_teamOfOtherTenant_should_notBeUsedToAddToSimulation(Route route) throws Exception {
    callerWorksInBothTenants();
    String teamOfB = teamOfTenantB();
    assertFixturesOfBothTenants(teamOfB);
    leaveTheTestTransaction();
    Answer unknown = addToSimulation(route, UUID.randomUUID().toString(), memberOfB);

    Answer ofB = addToSimulation(route, teamOfB, memberOfB);
    Answer ofA = addToSimulation(route, teamOfB, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the simulation of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A through the team of tenant B")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", teamOfB, "user_id", memberOfB))
        .as("team link row of the user of tenant B to the team of tenant B")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", teamOfB, "user_id", memberOfA))
        .as("team link row of the member of tenant A to the team of tenant B")
        .isZero();
    softly
        .assertThat(ofB.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly
        .assertThat(ofA.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation enables the players of a team of its own tenant only")
  void given_teamOfOtherTenant_should_notBeUsedToEnableOnSimulation(Route route) throws Exception {
    callerWorksInBothTenants();
    String teamOfB = teamOfTenantB();
    assertFixturesOfBothTenants(teamOfB);
    leaveTheTestTransaction();
    Answer unknown = enableOnSimulationOfTeam(route, UUID.randomUUID().toString(), memberOfB);

    Answer ofB = enableOnSimulationOfTeam(route, teamOfB, memberOfB);
    Answer ofA = enableOnSimulationOfTeam(route, teamOfB, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the simulation of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A through the team of tenant B")
        .isZero();
    softly
        .assertThat(ofB.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly
        .assertThat(ofA.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario adds the players of a team of its own tenant only")
  void given_teamOfOtherTenant_should_notBeUsedToAddToScenario(Route route) throws Exception {
    callerWorksInBothTenants();
    String teamOfB = teamOfTenantB();
    assertFixturesOfBothTenants(teamOfB);
    leaveTheTestTransaction();
    Answer unknown = addToScenario(route, UUID.randomUUID().toString(), memberOfB);

    Answer ofB = addToScenario(route, teamOfB, memberOfB);
    Answer ofA = addToScenario(route, teamOfB, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the scenario of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A through the team of tenant B")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", teamOfB, "user_id", memberOfB))
        .as("team link row of the user of tenant B to the team of tenant B")
        .isZero();
    softly
        .assertThat(rows("users_teams", "team_id", teamOfB, "user_id", memberOfA))
        .as("team link row of the member of tenant A to the team of tenant B")
        .isZero();
    softly
        .assertThat(ofB.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly
        .assertThat(ofA.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario enables the players of a team of its own tenant only")
  void given_teamOfOtherTenant_should_notBeUsedToEnableOnScenario(Route route) throws Exception {
    callerWorksInBothTenants();
    String teamOfB = teamOfTenantB();
    assertFixturesOfBothTenants(teamOfB);
    leaveTheTestTransaction();
    Answer unknown = enableOnScenarioOfTeam(route, UUID.randomUUID().toString(), memberOfB);

    Answer ofB = enableOnScenarioOfTeam(route, teamOfB, memberOfB);
    Answer ofA = enableOnScenarioOfTeam(route, teamOfB, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfB))
        .as("link row of the user of tenant B to the scenario of tenant A")
        .isZero();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A through the team of tenant B")
        .isZero();
    softly
        .assertThat(ofB.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly
        .assertThat(ofA.status())
        .as("status, as for an unknown team")
        .isEqualTo(unknown.status());
    softly.assertAll();
  }

  // Controls: the same caller, route and methods, with a team and a player of the parent's tenant

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation adds the member of its tenant to a team of its tenant")
  void given_callerInBothTenants_should_addMemberToSimulationTeamOfItsTenant(Route route)
      throws Exception {
    callerWorksInBothTenants();
    leaveTheTestTransaction();

    Answer answer = addToSimulation(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the simulation of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A simulation enables the member of its tenant on a team of its tenant")
  void given_callerInBothTenants_should_enableMemberOnSimulationTeamOfItsTenant(Route route)
      throws Exception {
    callerWorksInBothTenants();
    leaveTheTestTransaction();

    Answer answer = enableOnSimulation(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("exercises_teams_users", "exercise_id", exercise.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the simulation of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario adds the member of its tenant to a team of its tenant")
  void given_callerInBothTenants_should_addMemberToScenarioTeamOfItsTenant(Route route)
      throws Exception {
    callerWorksInBothTenants();
    leaveTheTestTransaction();

    Answer answer = addToScenario(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the scenario of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  @ParameterizedTest
  @EnumSource(value = Route.class, names = "CALLER_TENANT")
  @WithMockUser(isAdmin = true)
  @DisplayName("A scenario enables the member of its tenant on a team of its tenant")
  void given_callerInBothTenants_should_enableMemberOnScenarioTeamOfItsTenant(Route route)
      throws Exception {
    callerWorksInBothTenants();
    leaveTheTestTransaction();

    Answer answer = enableOnScenario(route, memberOfA);

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(
            rows("scenarios_teams_users", "scenario_id", scenario.getId(), "user_id", memberOfA))
        .as("link row of the member of tenant A to the scenario of tenant A")
        .isEqualTo(1);
    softly.assertThat(answer.status()).as("status").isBetween(200, 299);
    softly.assertAll();
  }

  // -- CALLS --

  private String teamPlayersUri(Route route) {
    return (route == Route.TENANT_PREFIXED ? "/api/tenants/" + tenantA : "/api")
        + "/teams/"
        + team.getId()
        + "/players";
  }

  private Answer setTeamPlayers(Route route, String... userIds) throws Exception {
    UpdateUsersTeamInput input = new UpdateUsersTeamInput();
    input.setUserIds(List.of(userIds));
    return send(teamPlayersUri(route), input);
  }

  private String simulationTeamUri(Route route, String teamId, String action) {
    return (route == Route.TENANT_PREFIXED
            ? TENANT_EXERCISE_URI.replace("{tenantId}", tenantA)
            : EXERCISE_URI)
        + "/"
        + exercise.getId()
        + "/teams/"
        + teamId
        + "/players/"
        + action;
  }

  private Answer addToSimulation(Route route, String userId) throws Exception {
    return addToSimulation(route, team.getId(), userId);
  }

  private Answer addToSimulation(Route route, String teamId, String userId) throws Exception {
    return send(simulationTeamUri(route, teamId, "add"), simulationInput(userId));
  }

  private Answer enableOnSimulation(Route route, String... userIds) throws Exception {
    return enableOnSimulationOfTeam(route, team.getId(), userIds);
  }

  private Answer enableOnSimulationOfTeam(Route route, String teamId, String... userIds)
      throws Exception {
    return send(simulationTeamUri(route, teamId, "enable"), simulationInput(userIds));
  }

  private ExerciseTeamPlayersEnableInput simulationInput(String... userIds) {
    ExerciseTeamPlayersEnableInput input = new ExerciseTeamPlayersEnableInput();
    input.setPlayersIds(List.of(userIds));
    return input;
  }

  private String scenarioTeamUri(Route route, String teamId, String action) {
    return (route == Route.TENANT_PREFIXED
            ? TENANT_SCENARIO_URI.replace("{tenantId}", tenantA)
            : SCENARIO_URI)
        + "/"
        + scenario.getId()
        + "/teams/"
        + teamId
        + "/players/"
        + action;
  }

  private Answer addToScenario(Route route, String userId) throws Exception {
    return addToScenario(route, team.getId(), userId);
  }

  private Answer addToScenario(Route route, String teamId, String userId) throws Exception {
    return send(scenarioTeamUri(route, teamId, "add"), scenarioInput(userId));
  }

  private Answer enableOnScenario(Route route, String... userIds) throws Exception {
    return enableOnScenarioOfTeam(route, team.getId(), userIds);
  }

  private Answer enableOnScenarioOfTeam(Route route, String teamId, String... userIds)
      throws Exception {
    return send(scenarioTeamUri(route, teamId, "enable"), scenarioInput(userIds));
  }

  private ScenarioTeamPlayersEnableInput scenarioInput(String... userIds) {
    ScenarioTeamPlayersEnableInput input = new ScenarioTeamPlayersEnableInput();
    input.setPlayersIds(List.of(userIds));
    return input;
  }

  /**
   * Sends the request and answers what the client gets. A failure no handler maps is not an answer:
   * it fails the test, so that a crash on two requests is never read as the same answer twice.
   */
  private Answer send(String uri, Object input) throws Exception {
    var response =
        mvc.perform(
                put(uri)
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn()
            .getResponse();
    return new Answer(response.getStatus(), response.getContentAsString());
  }

  // -- SQL, unscoped --

  private int rows(String table, String ownerColumn, String ownerId, String userColumn, String id) {
    assertThat(table).isNotBlank();
    return jdbc.queryForObject(
        "SELECT count(*) FROM "
            + table
            + " WHERE "
            + ownerColumn
            + " = ? AND "
            + userColumn
            + " = ?",
        Integer.class,
        ownerId,
        id);
  }
}

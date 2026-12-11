package io.openaev.rest.team;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ExerciseTeamUser;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.ScenarioTeamUser;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ExerciseTeamUserRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.ScenarioTeamUserRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exercise.form.ExerciseTeamPlayersEnableInput;
import io.openaev.rest.exercise.form.ScenarioTeamPlayersEnableInput;
import io.openaev.rest.team.form.UpdateUsersTeamInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Seeding, requests and reads shared by the tests on the players of a team, a simulation and a
 * scenario. Tenant A holds a team, a simulation and a scenario; one user is a member of A, one of B
 * only; the caller is a member of A.
 *
 * <p>The fixtures are written in the test transaction, which each test commits and leaves before
 * its requests: the enable routes answer a non-2xx status, and the rule does not depend on the
 * transaction of the test. The rows are then read in new transactions, in the scope of the tenant
 * that owns them. The users and the tenants the test creates are removed after it.
 *
 * <p>The {@code TestHelper} suffix marks the class as test plumbing for the write and read
 * detectors of the test runs, as for the other test helpers.
 */
abstract class TeamPlayersTestHelper extends IntegrationTest {

  /** Both forms of every route: the tenant is in the path, or the caller's only tenant. */
  enum Route {
    TENANT_PREFIXED,
    CALLER_TENANT
  }

  /** The parent whose team players a route adds, enables or removes. */
  enum Target {
    SIMULATION,
    SCENARIO
  }

  record Answer(int status, String body) {}

  /** Every target on both forms of its routes, as rows of a {@code @CsvSource} text block. */
  static final String TARGETS_AND_ROUTES =
      """
      SIMULATION, TENANT_PREFIXED
      SIMULATION, CALLER_TENANT
      SCENARIO, TENANT_PREFIXED
      SCENARIO, CALLER_TENANT
      """;

  @Autowired private MockMvc mvc;
  @Autowired TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private UserComposer userComposer;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Autowired private ScenarioTeamUserRepository scenarioTeamUserRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private RowTenantScope rowTenantScope;

  private final List<String> seededUsers = new ArrayList<>();
  String tenantA;
  String tenantB;
  String teamId;
  String exerciseId;
  String scenarioId;
  String memberOfA;
  String memberOfB;

  @BeforeEach
  void seedTenantsAndPlayers() throws Exception {
    userComposer.reset();
    tenantA = tenantIsolationHelper.createTenantWithCurrentUser("members-a").getId();
    tenantB = tenantIsolationHelper.createTenant("members-b").getId();
    Team newTeam = TeamFixture.getEmptyTeam();
    newTeam.setTenant(new Tenant(tenantA));
    Exercise newExercise = ExerciseFixture.createDefaultExercise();
    newExercise.setTenant(new Tenant(tenantA));
    Scenario newScenario = ScenarioFixture.createDefaultCrisisScenario();
    newScenario.setTenant(new Tenant(tenantA));
    teamId = teamRepository.save(newTeam).getId();
    exerciseId = exerciseRepository.save(newExercise).getId();
    scenarioId = scenarioRepository.save(newScenario).getId();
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
      for (String tenantId : List.of(tenantA, tenantB)) {
        attempt(failures, () -> removeLinksInTenant(userId, tenantId));
      }
      attempt(failures, () -> inTenant(tenantA, () -> userRepository.deleteByIdNative(userId)));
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

  private void removeLinksInTenant(String userId, String tenantId) {
    inTenant(
        tenantId,
        () -> {
          userRepository.removeTeamsOfTenant(userId, tenantId);
          userRepository.removeSimulationTeamUsersOfTenant(userId, tenantId);
          userRepository.removeScenarioTeamUsersOfTenant(userId, tenantId);
          return null;
        });
  }

  // -- FIXTURES --

  String playerOf(String tenantId) {
    User player = userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
    seededUsers.add(player.getId());
    tenantIsolationHelper.attachUserToTenant(player.getId(), tenantId);
    return player.getId();
  }

  String teamOfTenantB() {
    Team newTeam = TeamFixture.getEmptyTeam();
    newTeam.setTenant(new Tenant(tenantB));
    return teamRepository.save(newTeam).getId();
  }

  /** The player is linked to the team, which belongs to {@code teamTenant}, and active on it. */
  void link(Target target, String teamTenant, String linkedTeamId, String userId) {
    rowTenantScope.write(teamTenant, () -> userRepository.addTeam(userId, linkedTeamId));
    rowTenantScope.write(
        tenantA,
        () -> {
          Team team = teamRepository.findById(linkedTeamId).orElseThrow();
          User user = userRepository.findById(userId).orElseThrow();
          if (target == Target.SIMULATION) {
            ExerciseTeamUser active = new ExerciseTeamUser();
            active.setExercise(exerciseRepository.findById(exerciseId).orElseThrow());
            active.setTeam(team);
            active.setUser(user);
            exerciseTeamUserRepository.save(active);
          } else {
            ScenarioTeamUser active = new ScenarioTeamUser();
            active.setScenario(scenarioRepository.findById(scenarioId).orElseThrow());
            active.setTeam(team);
            active.setUser(user);
            scenarioTeamUserRepository.save(active);
          }
        });
  }

  /** Commits what the test wrote and ends the test transaction, so the request has none around. */
  void leaveTheTestTransaction() {
    entityManager.flush();
    entityManager.clear();
    TestTransaction.flagForCommit();
    TestTransaction.end();
  }

  // -- READS, in a new transaction scoped to the tenant that owns the row --

  /** The link rows of the user to the team, read in the scope of {@code teamTenant}. */
  int teamRows(String teamTenant, String linkedTeamId, String userId) {
    return read(
        teamTenant,
        () ->
            (int)
                teamRepository.findById(linkedTeamId).orElseThrow().getUsers().stream()
                    .filter(user -> userId.equals(user.getId()))
                    .count());
  }

  /**
   * The link rows of the user to the target of tenant A, through the given team, or through any
   * team when {@code linkedTeamId} is null.
   */
  int activeRows(Target target, String linkedTeamId, String userId) {
    return read(
        tenantA,
        () -> {
          List<List<String>> links =
              target == Target.SIMULATION
                  ? exerciseRepository.findById(exerciseId).orElseThrow().getTeamUsers().stream()
                      .map(
                          row ->
                              List.of(
                                  row.getCompositeId().getTeamId(),
                                  row.getCompositeId().getUserId()))
                      .toList()
                  : scenarioRepository.findById(scenarioId).orElseThrow().getTeamUsers().stream()
                      .map(
                          row ->
                              List.of(
                                  row.getCompositeId().getTeamId(),
                                  row.getCompositeId().getUserId()))
                      .toList();
          return (int)
              links.stream()
                  .filter(link -> linkedTeamId == null || linkedTeamId.equals(link.get(0)))
                  .filter(link -> userId.equals(link.get(1)))
                  .count();
        });
  }

  /** The tenant of the team, read in the scope of {@code tenantId}: null when it is not found. */
  String tenantOfTeam(String tenantId, String linkedTeamId) {
    return read(
        tenantId,
        () ->
            teamRepository
                .findById(linkedTeamId)
                .map(
                    team ->
                        (String)
                            entityManager
                                .getEntityManagerFactory()
                                .getPersistenceUnitUtil()
                                .getIdentifier(team.getTenant()))
                .orElse(null));
  }

  boolean isMember(String userId, String tenantId) {
    return read(tenantId, () -> tenantRepository.existsByUserIdAndTenantId(userId, tenantId));
  }

  private <T> T read(String tenantId, Supplier<T> work) {
    return tenantTx.executeReadOnly(TxCtx.forTenant(tenantId), work);
  }

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }

  // -- CALLS --

  Answer setTeamPlayers(Route route, String... userIds) throws Exception {
    UpdateUsersTeamInput input = new UpdateUsersTeamInput();
    input.setUserIds(List.of(userIds));
    String teams =
        route == Route.TENANT_PREFIXED ? TENANT_TEAM_URI.replace("{tenantId}", tenantA) : TEAM_URI;
    return send(teams + "/" + teamId + "/players", input);
  }

  /** Adds the players to the team on the target. */
  Answer add(Target target, Route route, String linkedTeamId, String... userIds) throws Exception {
    return send(teamPlayersUri(target, route, linkedTeamId, "add"), input(target, userIds));
  }

  /** Enables the players of the team on the target. */
  Answer enable(Target target, Route route, String linkedTeamId, String... userIds)
      throws Exception {
    return send(teamPlayersUri(target, route, linkedTeamId, "enable"), input(target, userIds));
  }

  /** Removes the players from the team on the target. */
  Answer remove(Target target, Route route, String linkedTeamId, String... userIds)
      throws Exception {
    return send(teamPlayersUri(target, route, linkedTeamId, "remove"), input(target, userIds));
  }

  private String teamPlayersUri(Target target, Route route, String linkedTeamId, String action) {
    String base =
        target == Target.SIMULATION
            ? (route == Route.TENANT_PREFIXED
                    ? TENANT_EXERCISE_URI.replace("{tenantId}", tenantA)
                    : EXERCISE_URI)
                + "/"
                + exerciseId
            : (route == Route.TENANT_PREFIXED
                    ? TENANT_SCENARIO_URI.replace("{tenantId}", tenantA)
                    : SCENARIO_URI)
                + "/"
                + scenarioId;
    return base + "/teams/" + linkedTeamId + "/players/" + action;
  }

  private Object input(Target target, String... userIds) {
    if (target == Target.SIMULATION) {
      ExerciseTeamPlayersEnableInput input = new ExerciseTeamPlayersEnableInput();
      input.setPlayersIds(List.of(userIds));
      return input;
    }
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
}

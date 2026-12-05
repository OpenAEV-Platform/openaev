package io.openaev.rest.team;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A team created or upserted with simulation or scenario ids is linked to them only when the caller
 * holds the update right on each of them, by capability or by a planner grant.
 *
 * <p>The caller is a non-admin member of tenant A with the team management capability and read
 * access to assessments. The class is not transactional: the access check reads committed rows, and
 * the refusal must leave no row behind; rows are read back through JDBC and removed with the
 * tenants in {@code @AfterEach}.
 */
@WithMockUser(isAdmin = false)
@DisplayName("A team linked to a simulation or a scenario needs the update right on it")
class TeamCreateContextRightApiTest extends IntegrationTest {

  /** What the caller holds on the contexts named by the request. */
  enum Right {
    NONE,
    OBSERVER_GRANT,
    PLANNER_ON_ONE_OF_TWO,
    CAPABILITY,
    PLANNER_GRANT,
    PLANNER_ON_BOTH
  }

  private static final Set<Capability> TEAM_AND_READ =
      Set.of(Capability.MANAGE_TEAMS_AND_PLAYERS, Capability.ACCESS_ASSESSMENT);
  private static final String EXERCISE_LINKS =
      "SELECT count(*) FROM exercises_teams WHERE exercise_id = ?";
  private static final String SCENARIO_LINKS =
      "SELECT count(*) FROM scenarios_teams WHERE scenario_id = ?";
  private static final String TEAMS_BY_NAME =
      "SELECT count(*) FROM teams WHERE team_name = ? AND tenant_id = ?";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ScenarioRepository scenarioRepository;

  private String tenantA;
  private String tenantB;
  private Exercise exercise;
  private Scenario scenario;

  @BeforeEach
  void seedTenantAWithAContextOfEachKind() throws Exception {
    tenantA =
        tenantHelper.createTenantWithCapabilities("team-context-right-a", TEAM_AND_READ).getId();
    exercise = newExercise(tenantA);
    scenario = newScenario(tenantA);
  }

  @AfterEach
  void removeCommittedRows() {
    tenantHelper.deleteCommittedTenants(
        tenantB == null ? new String[] {tenantA} : new String[] {tenantA, tenantB});
  }

  /** Route (create or upsert) x context x URL form x contextual flag; one contextual upsert. */
  static Stream<Arguments> routes() {
    return Stream.concat(
        Stream.of("", "/upsert")
            .flatMap(
                route ->
                    Stream.of("simulation", "scenario")
                        .flatMap(
                            context ->
                                Stream.of(true, false)
                                    .map(
                                        prefixed ->
                                            Arguments.of(route, context, prefixed, false)))),
        Stream.of(Arguments.of("/upsert", "simulation", true, true)));
  }

  static Stream<Arguments> noLinkRoutes() {
    return Stream.of("", "/upsert")
        .flatMap(route -> Stream.of(true, false).map(prefixed -> Arguments.of(route, prefixed)));
  }

  static Stream<Arguments> routesWith(Right... rights) {
    return Stream.of(rights)
        .flatMap(
            right ->
                Stream.of("", "/upsert")
                    .flatMap(
                        route ->
                            Stream.of("simulation", "scenario")
                                .map(context -> Arguments.of(route, context, true, false, right))));
  }

  static Stream<Arguments> refused() {
    return Stream.concat(
        routes().map(a -> Arguments.of(withRight(a, Right.NONE))),
        routesWith(Right.OBSERVER_GRANT, Right.PLANNER_ON_ONE_OF_TWO));
  }

  static Stream<Arguments> allowed() {
    return Stream.concat(
        routes().map(a -> Arguments.of(withRight(a, Right.CAPABILITY))),
        routesWith(Right.PLANNER_GRANT, Right.PLANNER_ON_BOTH));
  }

  private static Object[] withRight(Arguments a, Right right) {
    Object[] base = a.get();
    return new Object[] {base[0], base[1], base[2], base[3], right};
  }

  @ParameterizedTest(name = "{index}: route [{0}] context {1} prefixed {2} contextual {3} {4}")
  @MethodSource("refused")
  @DisplayName("given no update right on a named context when a team names it then 403 and no link")
  void given_noUpdateRight_should_refuseTheTeamNamingTheContext(
      String route, String context, boolean prefixed, boolean contextual, Right right)
      throws Exception {
    // Arrange
    List<String> ids = arrange(right, context);
    String name = "team-context-" + UUID.randomUUID();

    // Act
    int status = send(route, context, prefixed, name, contextual, ids);

    // Assert
    assertThat(status).as("status of the request").isEqualTo(403);
    assertSoftly(
        softly -> {
          softly.assertThat(links(context, ids)).as("link rows of the contexts").isZero();
          softly.assertThat(teamsNamed(name)).as("teams created").isZero();
        });
  }

  @ParameterizedTest(name = "{index}: route [{0}] context {1} prefixed {2} contextual {3} {4}")
  @MethodSource("allowed")
  @DisplayName("given the update right on every named context when a team names them then linked")
  void given_updateRight_should_linkTheTeamToTheContext(
      String route, String context, boolean prefixed, boolean contextual, Right right)
      throws Exception {
    // Arrange
    List<String> ids = arrange(right, context);
    String name = "team-context-" + UUID.randomUUID();

    // Act
    int status = send(route, context, prefixed, name, contextual, ids);

    // Assert
    assertThat(status).as("status of the request").isEqualTo(200);
    assertSoftly(
        softly -> {
          softly
              .assertThat(links(context, ids))
              .as("link rows of the contexts")
              .isEqualTo(ids.size());
          softly.assertThat(teamsNamed(name)).as("teams created").isEqualTo(1);
        });
  }

  @ParameterizedTest(name = "{index}: route [{0}] prefixed {1}")
  @MethodSource("noLinkRoutes")
  @DisplayName("given no linked id when a team is created then the team right is enough")
  void given_noLinkedId_should_createTheTeam(String route, boolean prefixed) throws Exception {
    // Arrange
    String name = "team-context-" + UUID.randomUUID();

    // Act
    int status = send(route, "none", prefixed, name, false, List.of());

    // Assert
    assertThat(status).as("status of the request").isEqualTo(200);
    assertThat(teamsNamed(name)).as("teams created").isEqualTo(1);
  }

  @ParameterizedTest(name = "{index}: route [{0}] context {1}")
  @MethodSource("otherTenantRoutes")
  @DisplayName("given an id of another tenant when a team names it then it is dropped, not refused")
  void given_idOfAnotherTenant_should_createTheTeamWithoutLink(String route, String context)
      throws Exception {
    // Arrange
    tenantB = tenantHelper.createTenant("team-context-right-b").getId();
    String otherId =
        "simulation".equals(context) ? newExercise(tenantB).getId() : newScenario(tenantB).getId();
    String name = "team-context-" + UUID.randomUUID();

    // Act
    int status = send(route, context, true, name, false, List.of(otherId));

    // Assert
    assertThat(status).as("status of the request").isEqualTo(200);
    assertSoftly(
        softly -> {
          softly
              .assertThat(links(context, List.of(otherId)))
              .as("link rows of the other tenant's context")
              .isZero();
          softly.assertThat(teamsNamed(name)).as("teams created").isEqualTo(1);
        });
  }

  static Stream<Arguments> otherTenantRoutes() {
    return routesWith(Right.NONE).map(a -> Arguments.of(a.get()[0], a.get()[1]));
  }

  @ParameterizedTest(name = "{index}: context {0}")
  @ValueSource(strings = {"simulation", "scenario"})
  @DisplayName("given a taken name and no update right when a team is created then 403 first")
  void given_takenNameAndNoUpdateRight_should_answerForbidden(String context) throws Exception {
    // Arrange
    String name = "team-context-" + UUID.randomUUID();
    assertThat(send("", "none", true, name, false, List.of()))
        .as("status of the seed team")
        .isEqualTo(200);
    List<String> ids = arrange(Right.NONE, context);

    // Act
    int status = send("", context, true, name, false, ids);

    // Assert
    assertThat(status).as("status of the request").isEqualTo(403);
    assertThat(links(context, ids)).as("link rows of the contexts").isZero();
  }

  @Test
  @DisplayName("given an existing team when it is upserted then the update right is not asked")
  void given_existingTeam_should_upsertWithoutTheUpdateRight() throws Exception {
    // Arrange
    String name = "team-context-" + UUID.randomUUID();
    assertThat(send("", "none", true, name, false, List.of()))
        .as("status of the seed team")
        .isEqualTo(200);

    // Act
    int status = send("/upsert", "simulation", true, name, false, List.of(exercise.getId()));

    // Assert
    assertThat(status).as("status of the request").isEqualTo(200);
    assertThat(links("simulation", List.of(exercise.getId())))
        .as("link rows of the context")
        .isZero();
  }

  /** Gives the caller the right under test and returns the ids the request names. */
  private List<String> arrange(Right right, String context) {
    boolean simulation = "simulation".equals(context);
    List<String> ids = new ArrayList<>(List.of(simulation ? exercise.getId() : scenario.getId()));
    String second = simulation ? newExercise(tenantA).getId() : newScenario(tenantA).getId();
    switch (right) {
      case NONE -> {}
      case OBSERVER_GRANT -> grant("OBSERVER", context, ids.get(0));
      case CAPABILITY ->
          tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      case PLANNER_GRANT -> grant("PLANNER", context, ids.get(0));
      case PLANNER_ON_ONE_OF_TWO, PLANNER_ON_BOTH -> {
        grant("PLANNER", context, ids.get(0));
        if (right == Right.PLANNER_ON_BOTH) {
          grant("PLANNER", context, second);
        }
        ids.add(second);
      }
    }
    return ids;
  }

  /** A grant of the caller's group of tenant A, written as the product stores it. */
  private void grant(String type, String context, String resourceId) {
    String resourceType = "simulation".equals(context) ? "SIMULATION" : "SCENARIO";
    List<String> groups =
        jdbc.queryForList(
            "SELECT ug.group_id FROM users_groups ug JOIN groups g ON g.group_id = ug.group_id"
                + " WHERE ug.user_id = ? AND g.tenant_id = ?",
            String.class,
            currentUser().getId(),
            tenantA);
    assertThat(groups).as("groups of the caller in tenant A").isNotEmpty();
    groups.forEach(
        group ->
            jdbc.update(
                "INSERT INTO grants (grant_id, grant_name, grant_group, grant_resource,"
                    + " grant_resource_type) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(),
                type,
                group,
                resourceId,
                resourceType));
  }

  private Exercise newExercise(String tenant) {
    Exercise created = ExerciseFixture.getExercise();
    created.setName("team-context-exercise-" + UUID.randomUUID());
    created.setTenant(new Tenant(tenant));
    return exerciseRepository.save(created);
  }

  private Scenario newScenario(String tenant) {
    Scenario created = ScenarioFixture.getScenario();
    created.setName("team-context-scenario-" + UUID.randomUUID());
    created.setTenant(new Tenant(tenant));
    return scenarioRepository.save(created);
  }

  private int send(
      String route,
      String context,
      boolean prefixed,
      String name,
      boolean contextual,
      List<String> ids)
      throws Exception {
    String url = prefixed ? TENANT_PREFIX + "/teams" + route : TEAM_URI + route;
    Map<String, Object> body = new HashMap<>();
    body.put("team_name", name);
    body.put("team_contextual", contextual);
    if (!ids.isEmpty()) {
      body.put("simulation".equals(context) ? "team_exercises" : "team_scenarios", ids);
    }
    return mvc.perform(
            post(url, prefixed ? new Object[] {tenantA} : new Object[0])
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int links(String context, List<String> ids) {
    String sql = "simulation".equals(context) ? EXERCISE_LINKS : SCENARIO_LINKS;
    return ids.stream().mapToInt(id -> jdbc.queryForObject(sql, Integer.class, id)).sum();
  }

  private Integer teamsNamed(String name) {
    return jdbc.queryForObject(TEAMS_BY_NAME, Integer.class, name, tenantA);
  }
}

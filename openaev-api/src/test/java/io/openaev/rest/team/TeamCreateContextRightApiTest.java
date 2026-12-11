package io.openaev.rest.team;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.rest.team.TeamApi.TEAM_UPSERT_URI;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_UPSERT_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_URI;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A team created or upserted with simulation or scenario ids is linked to them only when the caller
 * holds the update right on each of them, by capability or by a planner grant.
 *
 * <p>The caller is a non-admin member of tenant A with the team management capability and read
 * access to assessments. The tests run outside a test transaction: the refusal rolls back the
 * request's own transaction, and the rows are read back after it, in the scope of the tenants that
 * own them. The tenants and their rows are removed in {@code @AfterEach}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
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

  /** The route of the request, and whether it sends a contextual team. */
  @RequiredArgsConstructor
  enum Route {
    CREATE(TEAM_URI, TENANT_TEAM_URI, false),
    UPSERT(TEAM_UPSERT_URI, TENANT_TEAM_UPSERT_URI, false),
    UPSERT_CONTEXTUAL(TEAM_UPSERT_URI, TENANT_TEAM_UPSERT_URI, true);

    final String uri;
    final String tenantUri;
    final boolean contextual;
  }

  enum UrlForm {
    TENANT_PREFIXED,
    NON_PREFIXED
  }

  /** A kind of context: the body key of its ids and the resource type of its grants. */
  @RequiredArgsConstructor
  enum Kind {
    SIMULATION("team_exercises", Grant.GRANT_RESOURCE_TYPE.SIMULATION),
    SCENARIO("team_scenarios", Grant.GRANT_RESOURCE_TYPE.SCENARIO);

    final String bodyKey;
    final Grant.GRANT_RESOURCE_TYPE grantType;
  }

  /** The kinds of the first and of the second context a request names. */
  @RequiredArgsConstructor
  enum Context {
    SIMULATION(Kind.SIMULATION, Kind.SIMULATION),
    SCENARIO(Kind.SCENARIO, Kind.SCENARIO),
    SIMULATION_AND_SCENARIO(Kind.SIMULATION, Kind.SCENARIO);

    final Kind first;
    final Kind second;
  }

  /** A context named by a request. */
  record Named(Kind kind, String id) {}

  /** The rows read back after a request: the contexts found, their teams, the teams named. */
  record Stored(Set<String> contextIds, List<String> linkedTeamNames, List<String> namedTeamIds) {}

  private static final Set<Capability> TEAM_AND_READ =
      Set.of(Capability.MANAGE_TEAMS_AND_PLAYERS, Capability.ACCESS_ASSESSMENT);
  private static final List<Route> ROUTES = List.of(Route.CREATE, Route.UPSERT);
  private static final List<Context> ONE_KIND = List.of(Context.SIMULATION, Context.SCENARIO);
  private static final UrlForm PREFIXED = UrlForm.TENANT_PREFIXED;

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private GrantComposer grantComposer;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private GroupRepository groupRepository;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void createTenantA() throws Exception {
    exerciseComposer.reset();
    scenarioComposer.reset();
    grantComposer.reset();
    tenantB = null;
    tenantA =
        tenantHelper.createTenantWithCapabilities("team-context-right-a", TEAM_AND_READ).getId();
  }

  @AfterEach
  void removeCommittedRows() {
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  /**
   * Route x one-kind context x URL form with {@code right}, the contextual upsert, the
   * tenant-prefixed rows of each of {@code prefixedRights}, then a request naming both kinds.
   */
  static Stream<Arguments> rows(Right right, List<Right> prefixedRights, Right bothKindsRight) {
    List<Arguments> rows = new ArrayList<>();
    for (Route route : ROUTES) {
      for (Context context : ONE_KIND) {
        for (UrlForm form : UrlForm.values()) {
          rows.add(Arguments.of(route, context, form, right));
        }
      }
    }
    rows.add(Arguments.of(Route.UPSERT_CONTEXTUAL, Context.SIMULATION, PREFIXED, right));
    for (Right prefixedRight : prefixedRights) {
      for (Route route : ROUTES) {
        for (Context context : ONE_KIND) {
          rows.add(Arguments.of(route, context, PREFIXED, prefixedRight));
        }
      }
    }
    rows.add(Arguments.of(Route.CREATE, Context.SIMULATION_AND_SCENARIO, PREFIXED, bothKindsRight));
    return rows.stream();
  }

  @Nested
  @DisplayName("Rule: a team names a context only with the update right on it")
  class LinkRule {

    static Stream<Arguments> refused() {
      return rows(
          Right.NONE,
          List.of(Right.OBSERVER_GRANT, Right.PLANNER_ON_ONE_OF_TWO),
          Right.PLANNER_ON_ONE_OF_TWO);
    }

    @ParameterizedTest(name = "{index}: {0} {1} {2} {3}")
    @MethodSource("refused")
    @DisplayName(
        "given no update right on a named context when a team names it then 403 and no link")
    void given_noUpdateRight_should_refuseTheTeamNamingTheContext(
        Route route, Context context, UrlForm form, Right right) throws Exception {
      // Arrange
      List<Named> named = arrange(right, context);
      String name = uniqueTeamName();

      // Act
      MvcResult result = send(route, form, name, named);

      // Assert
      assertThat(result.getResponse().getStatus()).as("status of the request").isEqualTo(403);
      assertStored(named, name, List.of(), 0, tenantA);
    }

    @ParameterizedTest(name = "{index}: context {0}")
    @EnumSource(names = {"SIMULATION", "SCENARIO"})
    @DisplayName("given a taken name and no update right when a team is created then 403 first")
    void given_takenNameAndNoUpdateRight_should_answerForbidden(Context context) throws Exception {
      // Arrange
      String name = seedTeam();
      List<Named> named = arrange(Right.NONE, context);

      // Act
      MvcResult result = send(Route.CREATE, PREFIXED, name, named);

      // Assert
      assertThat(result.getResponse().getStatus()).as("status of the request").isEqualTo(403);
      assertStored(named, name, List.of(), 1, tenantA);
    }
  }

  @Nested
  @DisplayName("Controls: the team is created, and linked where the caller holds the right")
  class Controls {

    static Stream<Arguments> allowed() {
      return rows(
          Right.CAPABILITY,
          List.of(Right.PLANNER_GRANT, Right.PLANNER_ON_BOTH),
          Right.PLANNER_ON_BOTH);
    }

    static Stream<Arguments> noLinkRoutes() {
      return ROUTES.stream()
          .flatMap(route -> Stream.of(UrlForm.values()).map(form -> Arguments.of(route, form)));
    }

    static Stream<Arguments> otherTenantRoutes() {
      return ROUTES.stream()
          .flatMap(route -> ONE_KIND.stream().map(context -> Arguments.of(route, context)));
    }

    @ParameterizedTest(name = "{index}: {0} {1} {2} {3}")
    @MethodSource("allowed")
    @DisplayName("given the update right on every named context when a team names them then linked")
    void given_updateRight_should_linkTheTeamToTheContext(
        Route route, Context context, UrlForm form, Right right) throws Exception {
      // Arrange
      List<Named> named = arrange(right, context);
      String name = uniqueTeamName();

      // Act
      MvcResult result = send(route, form, name, named);

      // Assert
      assertTeamInBody(result, name, named);
      assertStored(named, name, Collections.nCopies(named.size(), name), 1, tenantA);
    }

    @ParameterizedTest(name = "{index}: {0} {1}")
    @MethodSource("noLinkRoutes")
    @DisplayName("given no linked id when a team is created then the team right is enough")
    void given_noLinkedId_should_createTheTeam(Route route, UrlForm form) throws Exception {
      // Arrange
      String name = uniqueTeamName();

      // Act
      MvcResult result = send(route, form, name, List.of());

      // Assert
      assertTeamInBody(result, name, List.of());
      assertStored(List.of(), name, List.of(), 1, tenantA);
    }

    @ParameterizedTest(name = "{index}: {0} {1}")
    @MethodSource("otherTenantRoutes")
    @DisplayName(
        "given an id of another tenant when a team names it then it is dropped, not refused")
    void given_idOfAnotherTenant_should_createTheTeamWithoutLink(Route route, Context context)
        throws Exception {
      // Arrange
      tenantB = tenantHelper.createTenant("team-context-right-b").getId();
      List<Named> named = List.of(newContext(context.first, tenantB));
      String name = uniqueTeamName();

      // Act
      MvcResult result = send(route, PREFIXED, name, named);

      // Assert
      assertTeamInBody(result, name, List.of());
      assertStored(named, name, List.of(), 1, tenantA, tenantB);
    }

    @Test
    @DisplayName("given an existing team when it is upserted then the update right is not asked")
    void given_existingTeam_should_upsertWithoutTheUpdateRight() throws Exception {
      // Arrange
      String name = seedTeam();
      List<Named> named = List.of(newContext(Kind.SIMULATION, tenantA));

      // Act
      MvcResult result = send(Route.UPSERT, PREFIXED, name, named);

      // Assert
      assertTeamInBody(result, name, List.of());
      assertStored(named, name, List.of(), 1, tenantA);
    }
  }

  /** Gives the caller the right under test and returns the contexts the request names. */
  private List<Named> arrange(Right right, Context context) {
    Named first = newContext(context.first, tenantA);
    Named second = newContext(context.second, tenantA);
    List<Named> named = new ArrayList<>(List.of(first));
    switch (right) {
      case NONE -> {}
      case OBSERVER_GRANT -> grant(Grant.GRANT_TYPE.OBSERVER, first);
      case CAPABILITY ->
          tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      case PLANNER_GRANT -> grant(Grant.GRANT_TYPE.PLANNER, first);
      case PLANNER_ON_ONE_OF_TWO, PLANNER_ON_BOTH -> {
        grant(Grant.GRANT_TYPE.PLANNER, first);
        if (right == Right.PLANNER_ON_BOTH) {
          grant(Grant.GRANT_TYPE.PLANNER, second);
        }
        named.add(second);
      }
    }
    return named;
  }

  /** A grant to each group of the caller in tenant A, written in the scope of tenant A. */
  private void grant(Grant.GRANT_TYPE type, Named context) {
    String callerId = currentUser().getId();
    rowTenantScope.write(
        tenantA,
        () -> {
          List<Group> groups =
              groupRepository.findAllByTenantId(tenantA).stream()
                  .filter(g -> groupRepository.findUserIdsByGroupId(g.getId()).contains(callerId))
                  .toList();
          assertThat(groups).as("groups of the caller in tenant A").isNotEmpty();
          groups.forEach(
              group ->
                  grantComposer
                      .forGrant(
                          GrantFixture.getGrant(
                              context.id(), context.kind().grantType, type, group))
                      .persist());
        });
  }

  private Named newContext(Kind kind, String tenant) {
    String id =
        switch (kind) {
          case SIMULATION ->
              exerciseComposer
                  .forExercise(ExerciseFixture.getExercise())
                  .withTenant(new Tenant(tenant))
                  .persist()
                  .get()
                  .getId();
          case SCENARIO ->
              scenarioComposer
                  .forScenario(ScenarioFixture.getScenario())
                  .withTenant(new Tenant(tenant))
                  .persist()
                  .get()
                  .getId();
        };
    return new Named(kind, id);
  }

  private static String uniqueTeamName() {
    return TeamFixture.createTeamWithName(null).getName();
  }

  /** Creates a team of tenant A with no linked context and returns its name. */
  private String seedTeam() throws Exception {
    String name = uniqueTeamName();
    assertThat(send(Route.CREATE, PREFIXED, name, List.of()).getResponse().getStatus())
        .as("status of the seed team")
        .isEqualTo(200);
    return name;
  }

  private MvcResult send(Route route, UrlForm form, String name, List<Named> named)
      throws Exception {
    Map<String, Object> body = new HashMap<>();
    body.put("team_name", name);
    body.put("team_contextual", route.contextual);
    body.putAll(
        named.stream().collect(groupingBy(n -> n.kind().bodyKey, mapping(Named::id, toList()))));
    boolean prefixed = form == UrlForm.TENANT_PREFIXED;
    return mvc.perform(
            post(
                    prefixed ? route.tenantUri : route.uri,
                    prefixed ? new Object[] {tenantA} : new Object[0])
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
                .with(csrf()))
        .andReturn();
  }

  /**
   * The request succeeded and its body is the team named {@code name}, linked to {@code linked}.
   */
  private static void assertTeamInBody(MvcResult result, String name, List<Named> linked)
      throws Exception {
    assertThat(result.getResponse().getStatus()).as("status of the request").isEqualTo(200);
    String body = result.getResponse().getContentAsString();
    assertThatJson(body).node("team_name").isEqualTo(name);
    for (Kind kind : Kind.values()) {
      assertThatJson(body)
          .node(kind.bodyKey)
          .isArray()
          .containsExactlyInAnyOrderElementsOf(idsOf(linked, kind));
    }
  }

  /**
   * Reads back, in the scope of {@code owners}, the contexts of {@code named} with the names of
   * their teams, and the teams of tenant A named {@code name}. A context found is the witness that
   * the scope sees the rows an empty list is about.
   */
  private void assertStored(
      List<Named> named, String name, List<String> linkedTeamNames, int teams, String... owners) {
    Stored stored =
        tenantTx.executeReadOnly(
            TxCtx.forTenants(List.of(owners)),
            () -> {
              Map<String, List<String>> teamsByContext = new HashMap<>();
              exerciseRepository
                  .findAllById(idsOf(named, Kind.SIMULATION))
                  .forEach(e -> teamsByContext.put(e.getId(), namesOf(e.getTeams())));
              scenarioRepository
                  .findAllById(idsOf(named, Kind.SCENARIO))
                  .forEach(s -> teamsByContext.put(s.getId(), namesOf(s.getTeams())));
              return new Stored(
                  Set.copyOf(teamsByContext.keySet()),
                  teamsByContext.values().stream().flatMap(List::stream).toList(),
                  teamRepository
                      .findAllByNameIgnoreCaseAndTenantIdIn(name, List.of(tenantA))
                      .stream()
                      .map(Team::getId)
                      .toList());
            });
    assertSoftly(
        softly -> {
          softly
              .assertThat(stored.contextIds())
              .as("contexts read back")
              .isEqualTo(Set.copyOf(named.stream().map(Named::id).toList()));
          softly
              .assertThat(stored.linkedTeamNames())
              .as("teams linked to the contexts")
              .isEqualTo(linkedTeamNames);
          softly.assertThat(stored.namedTeamIds()).as("teams created").hasSize(teams);
        });
  }

  private static List<String> idsOf(List<Named> named, Kind kind) {
    return named.stream().filter(n -> n.kind() == kind).map(Named::id).toList();
  }

  private static List<String> namesOf(List<Team> teams) {
    return teams.stream().map(Team::getName).toList();
  }
}

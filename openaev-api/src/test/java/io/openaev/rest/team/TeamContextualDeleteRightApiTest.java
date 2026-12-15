package io.openaev.rest.team;

import static io.openaev.rest.team.TeamApi.TEAM_UPSERT_URI;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_UPSERT_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.rest.team.form.TeamCreateInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.helpers.GrantHelper;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.GroupFixtureWriter;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A contextual team is deleted only by a caller who holds the update right on each simulation and
 * scenario it belongs to. A team that is not contextual needs the team delete right only.
 *
 * <p>The caller is a member of tenant A with the team delete capability and read access to
 * assessments. The team belongs to a simulation or a scenario of tenant A and is a target of one of
 * its injects. An update of an existing team, by upsert or by id, does not change its contextual
 * status, so the rule applies after the update. The tests run outside a test transaction: a refusal
 * rolls back the request's own transaction, and the rows are read back after it, in the scope of
 * tenant A. The tenant and its rows are removed in {@code @AfterEach}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@WithMockUser(isAdmin = false)
@DisplayName("A contextual team is deleted with the update right on its simulation or scenario")
class TeamContextualDeleteRightApiTest extends IntegrationTest {

  /** What the caller holds, besides the team delete capability. */
  enum Right {
    NONE,
    OBSERVER_GRANT,
    PLATFORM_BYPASS,
    CAPABILITY,
    PLANNER_GRANT,
    TENANT_BYPASS
  }

  enum Kind {
    SIMULATION,
    SCENARIO
  }

  enum UrlForm {
    TENANT_PREFIXED,
    NON_PREFIXED
  }

  enum UpdateRoute {
    UPSERT,
    UPDATE_BY_ID
  }

  /** A team of tenant A, the inject that targets it and the simulation or scenario it is in. */
  record Seeded(String teamId, String injectId, Kind kind, String contextId) {}

  /** The team found, and the teams of the inject and of the context (null when the row is gone). */
  record Stored(List<String> teamIds, List<String> injectTeamIds, List<String> contextTeamIds) {}

  record TeamState(String name, String description, Boolean contextual) {}

  private static final Set<Capability> TEAM_DELETE_AND_READ =
      Set.of(Capability.DELETE_TEAMS_AND_PLAYERS, Capability.ACCESS_ASSESSMENT);
  private static final String UPDATED_DESCRIPTION = "updated description";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private GrantHelper grantHelper;
  @Autowired private TeamComposer teamComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TeamRepository teamRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private GroupFixtureWriter groupFixtureWriter;
  @Autowired private RoleRepository roleRepository;

  private String tenantA;
  private Group platformGroup;

  @BeforeEach
  void createTenantA() throws Exception {
    teamComposer.reset();
    injectComposer.reset();
    exerciseComposer.reset();
    scenarioComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    platformGroup = null;
    tenantA =
        tenantHelper
            .createTenantWithCapabilities("team-contextual-delete-a", TEAM_DELETE_AND_READ)
            .getId();
  }

  @AfterEach
  void removeCommittedRows() {
    if (platformGroup != null) {
      groupFixtureWriter.delete(platformGroup);
      tenantTx.executeAsPlatformWrite(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> platformGroup.getRoles().forEach(role -> roleRepository.deleteById(role.getId())));
    }
    tenantHelper.deleteCommittedTenants(tenantA);
  }

  static Stream<Arguments> rows(Right... rights) {
    List<Arguments> rows = new ArrayList<>();
    for (Right right : rights) {
      for (Kind kind : Kind.values()) {
        for (UrlForm form : UrlForm.values()) {
          rows.add(Arguments.of(right, kind, form));
        }
      }
    }
    return rows.stream();
  }

  @Nested
  @DisplayName("Rule: a contextual team is deleted only with the update right on its context")
  class DeleteRule {

    static Stream<Arguments> refused() {
      return rows(Right.NONE, Right.OBSERVER_GRANT, Right.PLATFORM_BYPASS);
    }

    @ParameterizedTest(name = "{index}: {0} {1} {2}")
    @MethodSource("refused")
    @DisplayName("given no update right on its context when a contextual team is deleted then 403")
    void given_noUpdateRightOnContext_should_refuseTheDelete(Right right, Kind kind, UrlForm form)
        throws Exception {
      // Arrange
      Seeded seeded = seed(kind, true, right);

      // Act
      int status = deleteTeam(form, seeded.teamId());

      // Assert
      Stored stored = read(seeded);
      assertSoftly(
          softly -> {
            softly.assertThat(status).as("status of the request").isEqualTo(403);
            softly.assertThat(stored).as("rows read back").isEqualTo(linked(seeded));
          });
    }
  }

  @Nested
  @DisplayName("Controls: the team is deleted with the update right, or when it is not contextual")
  class Controls {

    static Stream<Arguments> allowed() {
      return rows(Right.CAPABILITY, Right.PLANNER_GRANT, Right.TENANT_BYPASS);
    }

    static Stream<Arguments> contexts() {
      return Stream.of(Kind.values())
          .flatMap(kind -> Stream.of(UrlForm.values()).map(form -> Arguments.of(kind, form)));
    }

    @ParameterizedTest(name = "{index}: {0} {1} {2}")
    @MethodSource("allowed")
    @DisplayName("given the update right on its context when a contextual team is deleted then 200")
    void given_updateRightOnContext_should_deleteTheTeam(Right right, Kind kind, UrlForm form)
        throws Exception {
      // Arrange
      Seeded seeded = seed(kind, true, right);

      // Act
      int status = deleteTeam(form, seeded.teamId());

      // Assert
      assertThat(status).as("status of the request").isEqualTo(200);
      assertThat(read(seeded)).as("rows read back").isEqualTo(deleted());
    }

    @ParameterizedTest(name = "{index}: {0} {1}")
    @MethodSource("contexts")
    @WithMockUser(isAdmin = true)
    @DisplayName("given an administrator when a contextual team is deleted then 200")
    void given_administrator_should_deleteTheTeam(Kind kind, UrlForm form) throws Exception {
      // Arrange
      Seeded seeded = seed(kind, true, Right.NONE);

      // Act
      int status = deleteTeam(form, seeded.teamId());

      // Assert
      assertThat(status).as("status of the request").isEqualTo(200);
      assertThat(read(seeded)).as("rows read back").isEqualTo(deleted());
    }

    @ParameterizedTest(name = "{index}: {0}")
    @EnumSource(UrlForm.class)
    @DisplayName(
        "given a team that is not contextual when it is deleted then the team right is enough")
    void given_teamNotContextual_should_deleteWithTheTeamRight(UrlForm form) throws Exception {
      // Arrange
      Seeded seeded = seed(Kind.SIMULATION, false, Right.NONE);

      // Act
      int status = deleteTeam(form, seeded.teamId());

      // Assert
      assertThat(status).as("status of the request").isEqualTo(200);
      assertThat(read(seeded)).as("rows read back").isEqualTo(deleted());
    }
  }

  @Nested
  @DisplayName("Rule: an update of an existing team does not change its contextual status")
  class UpdateRule {

    static Stream<Arguments> updates() {
      return Stream.of(UpdateRoute.values())
          .flatMap(route -> Stream.of(UrlForm.values()).map(form -> Arguments.of(route, form)));
    }

    @ParameterizedTest(name = "{index}: {0} {1}")
    @MethodSource("updates")
    @DisplayName(
        "given a contextual team updated as not contextual then it is contextual and its delete is 403")
    void given_contextualTeamUpdatedAsNotContextual_should_stayContextual(
        UpdateRoute route, UrlForm form) throws Exception {
      // Arrange
      Seeded seeded = seed(Kind.SIMULATION, true, Right.NONE);
      TeamState before = state(seeded.teamId()).orElseThrow();

      // Act
      int updateStatus = updateTeam(route, form, seeded.teamId(), before.name(), false);
      int deleteStatus = deleteTeam(form, seeded.teamId());

      // Assert
      Optional<TeamState> after = state(seeded.teamId());
      Stored stored = read(seeded);
      assertSoftly(
          softly -> {
            softly.assertThat(before.contextual()).as("contextual before the update").isTrue();
            softly.assertThat(updateStatus).as("status of the update").isEqualTo(200);
            softly
                .assertThat(after)
                .as("team read back after the update")
                .hasValue(new TeamState(before.name(), UPDATED_DESCRIPTION, true));
            softly.assertThat(deleteStatus).as("status of the delete").isEqualTo(403);
            softly.assertThat(stored).as("rows read back").isEqualTo(linked(seeded));
          });
    }

    @ParameterizedTest(name = "{index}: {0} {1}")
    @MethodSource("updates")
    @DisplayName("given a team not contextual updated as contextual then it is not contextual")
    void given_teamNotContextualUpdatedAsContextual_should_stayNotContextual(
        UpdateRoute route, UrlForm form) throws Exception {
      // Arrange
      Seeded seeded = seed(Kind.SIMULATION, false, Right.NONE);
      TeamState before = state(seeded.teamId()).orElseThrow();

      // Act
      int status = updateTeam(route, form, seeded.teamId(), before.name(), true);

      // Assert
      assertThat(before.contextual()).as("contextual before the update").isFalse();
      assertThat(status).as("status of the update").isEqualTo(200);
      assertThat(state(seeded.teamId()))
          .as("team read back after the update")
          .hasValue(new TeamState(before.name(), UPDATED_DESCRIPTION, false));
    }
  }

  /**
   * A team of tenant A in a new simulation or scenario of tenant A, targeted by one of its injects,
   * and the caller holding {@code right}. The rows are read back once, as the witness that the read
   * of the assertion sees them.
   */
  private Seeded seed(Kind kind, boolean contextual, Right right) {
    TeamComposer.Composer team =
        teamComposer
            .forTeam(TeamFixture.getTeam(null, null, contextual))
            .withTenant(new Tenant(tenantA));
    rowTenantScope.write(tenantA, team::persist);
    InjectComposer.Composer inject =
        injectComposer.forInject(InjectFixture.getDefaultInject()).withTeam(team);
    List<Team> teams = new ArrayList<>(List.of(team.get()));
    Seeded seeded =
        switch (kind) {
          case SIMULATION -> {
            Exercise exercise =
                exerciseComposer
                    .forExercise(ExerciseFixture.getExercise(teams))
                    .withTenant(new Tenant(tenantA))
                    .withInject(inject)
                    .persist()
                    .get();
            give(
                right,
                () -> grantHelper.grantExerciseObserver(exercise),
                () -> grantHelper.grantExercisePlanner(exercise));
            yield new Seeded(team.get().getId(), inject.get().getId(), kind, exercise.getId());
          }
          case SCENARIO -> {
            Scenario scenario =
                scenarioComposer
                    .forScenario(ScenarioFixture.getScenario(teams, null))
                    .withTenant(new Tenant(tenantA))
                    .withInject(inject)
                    .persist()
                    .get();
            give(
                right,
                () -> grantHelper.grantScenarioObserver(scenario),
                () -> grantHelper.grantScenarioPlanner(scenario));
            yield new Seeded(team.get().getId(), inject.get().getId(), kind, scenario.getId());
          }
        };
    assertThat(read(seeded)).as("rows before the request").isEqualTo(linked(seeded));
    return seeded;
  }

  private void give(Right right, Runnable observerGrant, Runnable plannerGrant) {
    switch (right) {
      case NONE -> {}
      case OBSERVER_GRANT -> rowTenantScope.write(tenantA, observerGrant);
      case PLANNER_GRANT -> rowTenantScope.write(tenantA, plannerGrant);
      case CAPABILITY ->
          tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      case TENANT_BYPASS ->
          tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.BYPASS));
      case PLATFORM_BYPASS -> givePlatformBypass();
    }
  }

  /** A platform group, with no tenant, holding BYPASS, that the caller belongs to. */
  private void givePlatformBypass() {
    User caller = testUserHolder.get();
    var group = PlatformGroupFixture.getPlatformGroup("bypass-" + UUID.randomUUID());
    group.setUsers(List.of(caller));
    platformGroup =
        platformGroupComposer
            .forPlatformGroup(group)
            .withRole(
                platformRoleComposer.forPlatformRole(
                    PlatformRoleFixture.getPlatformRole(
                        "bypass-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
            .persist()
            .get();
  }

  private int deleteTeam(UrlForm form, String teamId) throws Exception {
    var request =
        form == UrlForm.TENANT_PREFIXED
            ? delete(TENANT_TEAM_URI + "/{teamId}", tenantA, teamId)
            : delete(TEAM_URI + "/{teamId}", teamId);
    return mvc.perform(request.with(csrf())).andReturn().getResponse().getStatus();
  }

  /** Sends the team's name, a new description and {@code contextual} through {@code route}. */
  private int updateTeam(
      UpdateRoute route, UrlForm form, String teamId, String name, boolean contextual)
      throws Exception {
    boolean prefixed = form == UrlForm.TENANT_PREFIXED;
    var request =
        switch (route) {
          case UPSERT -> prefixed ? post(TENANT_TEAM_UPSERT_URI, tenantA) : post(TEAM_UPSERT_URI);
          case UPDATE_BY_ID ->
              prefixed
                  ? put(TENANT_TEAM_URI + "/{teamId}", tenantA, teamId)
                  : put(TEAM_URI + "/{teamId}", teamId);
        };
    TeamCreateInput input = TeamFixture.createTeam();
    input.setName(name);
    input.setDescription(UPDATED_DESCRIPTION);
    input.setContextual(contextual);
    String body = objectMapper.writeValueAsString(input);
    return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body).with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  /** The team read in the scope of tenant A, which owns it; empty when the row is absent. */
  private Optional<TeamState> state(String teamId) {
    return tenantTx.executeReadOnly(
        TxCtx.forTenants(List.of(tenantA)),
        () ->
            teamRepository
                .findById(teamId)
                .map(
                    team ->
                        new TeamState(
                            team.getName(), team.getDescription(), team.getContextual())));
  }

  private static Stored linked(Seeded seeded) {
    List<String> team = List.of(seeded.teamId());
    return new Stored(team, team, team);
  }

  private static Stored deleted() {
    return new Stored(List.of(), List.of(), List.of());
  }

  /** The rows of {@code seeded}, read in the scope of tenant A, which owns them. */
  private Stored read(Seeded seeded) {
    return tenantTx.executeReadOnly(
        TxCtx.forTenants(List.of(tenantA)),
        () ->
            new Stored(
                teamRepository.findById(seeded.teamId()).stream().map(Team::getId).toList(),
                injectRepository
                    .findById(seeded.injectId())
                    .map(inject -> idsOf(inject.getTeams()))
                    .orElse(null),
                switch (seeded.kind()) {
                  case SIMULATION ->
                      exerciseRepository
                          .findById(seeded.contextId())
                          .map(exercise -> idsOf(exercise.getTeams()))
                          .orElse(null);
                  case SCENARIO ->
                      scenarioRepository
                          .findById(seeded.contextId())
                          .map(scenario -> idsOf(scenario.getTeams()))
                          .orElse(null);
                }));
  }

  private static List<String> idsOf(Collection<Team> teams) {
    return teams.stream().map(Team::getId).toList();
  }
}

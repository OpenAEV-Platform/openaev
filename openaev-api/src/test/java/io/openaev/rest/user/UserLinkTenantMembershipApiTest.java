package io.openaev.rest.user;

import static io.openaev.api.autonomous.AutonomousRunApi.AUTONOMOUS_URI;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.reporting.ReportingApi.REPORTINGS_URI;
import static io.openaev.rest.reporting.ReportingApi.TENANT_REPORTINGS_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.ExerciseFixture.createDefaultExercise;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.autonomous.dto.AutonomousTargetTeamInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Injector;
import io.openaev.database.model.Reporting;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ReportingRepository;
import io.openaev.database.repository.ReportingScheduleRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.repository.autonomous.AutonomousRunRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.execution.ExecutableInject;
import io.openaev.execution.ExecutionContext;
import io.openaev.executors.Executor;
import io.openaev.rest.reporting.form.ReportingScheduleInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.AutonomousRunFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.ReportingFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The users named by id in a request are linked only when they are members of the tenant of the
 * object written: the recipients of a report schedule, the players of a run's target team, and the
 * recipients of a directly executed inject. An id that is not a member of that tenant is dropped
 * and the members named next to it are linked. A target team and a direct inject that name ids of
 * which none is a member of the tenant answer 404 and write nothing.
 *
 * <p>Not transactional: a refusal rolls back inside the request's own transaction, as in
 * production, and each read opens its own transaction scoped to the tenants that own the rows. The
 * caller is a member of tenant A only, holding the capabilities of a seeded manager.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WithMockUser(isAdmin = false)
@DisplayName("User links to the members of a tenant")
class UserLinkTenantMembershipApiTest extends IntegrationTest {

  private static final String REPORTINGS = REPORTINGS_URI + "/{reportingId}/schedules";
  private static final String TENANT_REPORTINGS =
      TENANT_REPORTINGS_URI + "/{reportingId}/schedules";
  private static final String RUNS = AUTONOMOUS_URI + "/{runId}/target-teams";
  private static final String TENANT_RUNS = TENANT_PREFIX + "/autonomous-runs/{runId}/target-teams";
  private static final String SIMULATIONS = EXERCISE_URI + "/{simulationId}/inject";
  private static final String TENANT_SIMULATIONS = TENANT_EXERCISE_URI + "/{simulationId}/inject";

  private static final Set<Capability> CAPABILITIES =
      Set.of(
          Capability.MANAGE_REPORTINGS, Capability.LAUNCH_ASSESSMENT, Capability.ACCESS_ASSESSMENT);

  /** The writes that link users named by id. */
  enum Site {
    SCHEDULE_CREATE,
    SCHEDULE_UPDATE,
    TARGET_TEAM,
    DIRECT_INJECT
  }

  /** The two URL forms of a route: with the tenant in the path, and without. */
  enum Route {
    TENANT(TENANT_REPORTINGS, TENANT_RUNS, TENANT_SIMULATIONS),
    PLAIN(REPORTINGS, RUNS, SIMULATIONS);

    private final String schedules;
    private final String runs;
    private final String simulations;

    Route(String schedules, String runs, String simulations) {
      this.schedules = schedules;
      this.runs = runs;
      this.simulations = simulations;
    }
  }

  /** The user ids a request names, and whether the member of tenant A is among them. */
  enum IdSet {
    MEMBER(true),
    MIXED(true),
    WITH_FORMER_MEMBER(true),
    BLANK_AND_DUPLICATE(true),
    ONLY_B(false),
    ONLY_FORMER_MEMBER(false),
    UNKNOWN(false),
    EMPTY(false);

    private final boolean namesMemberOfA;

    IdSet(boolean namesMemberOfA) {
      this.namesMemberOfA = namesMemberOfA;
    }
  }

  /** The recipient ids an update sends for a schedule that holds a former member of tenant A. */
  enum SentRecipients {
    STORED,
    OMITTED,
    STORED_AND_MEMBER_OF_B
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private UserRepository userRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private ReportingRepository reportingRepository;
  @Autowired private ReportingScheduleRepository reportingScheduleRepository;
  @Autowired private AutonomousRunRepository autonomousRunRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private TeamComposer teamComposer;

  // The run route is EE-gated; the mock's license checks default to "active" (Mockito false).
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  // The real executor runs; the spy records who the direct execution is addressed to. It is reset
  // after each test (the default of @MockitoSpyBean).
  @MockitoSpyBean private Executor executor;

  private final List<String> createdUsers = new ArrayList<>();
  private final List<String> createdTeams = new ArrayList<>();
  private String tenantA;
  private String tenantB;
  private String memberOfA;
  private String memberOfB;
  private String formerMemberOfA;
  private String reportingOfA;
  private String runOfA;
  private String simulationOfA;
  private String contractOfA;

  @BeforeEach
  void seedTwoTenantsAndOneUserInEach() throws Exception {
    // Arrange: the caller belongs to tenant A only
    exerciseComposer.reset();
    injectorContractComposer.reset();
    teamComposer.reset();
    tenantA = tenantHelper.createTenantWithCapabilities("link-a", CAPABILITIES).getId();
    tenantB = tenantHelper.createTenant("link-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    memberOfA = createUserIn(tenantA);
    memberOfB = createUserIn(tenantB);
    formerMemberOfA = createUserIn(tenantA);
    detach(formerMemberOfA, tenantA);
    simulationOfA =
        exerciseComposer
            .forExercise(createDefaultExercise())
            .withTenant(new Tenant(tenantA))
            .persist()
            .get()
            .getId();
    contractOfA =
        inTenant(
            tenantA,
            () -> {
              Injector injector = InjectorFixture.createDefaultPayloadInjector();
              injector.setTenantId(tenantA);
              return injectorContractComposer
                  .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
                  .withTenant(new Tenant(tenantA))
                  .withInjector(injector)
                  .persist()
                  .get()
                  .getId();
            });
    reportingOfA =
        inTenant(
            tenantA,
            () -> {
              Reporting reporting = ReportingFixture.createDefaultReporting();
              reporting.setTenant(new Tenant(tenantA));
              return reportingRepository.save(reporting).getId();
            });
    runOfA =
        inTenant(
            tenantA,
            () ->
                autonomousRunRepository
                    .save(AutonomousRunFixture.createRunningRun(new Tenant(tenantA), simulationOfA))
                    .getId());
  }

  @AfterEach
  void deleteTheTenantsAndTheirUsers() {
    // The schedules, the reporting and the run go with the tenants (ON DELETE CASCADE); the
    // injects, the teams and the users are removed here.
    inBothTenants(
        () -> {
          injectRepository.deleteAll(injectRepository.findByExerciseId(simulationOfA));
          teamRepository.deleteAllById(createdTeams);
          tenantHelper.deleteCommittedTenants(tenantA, tenantB);
          userRepository.deleteAllById(createdUsers);
          return null;
        });
    createdTeams.clear();
    createdUsers.clear();
  }

  @Nested
  @DisplayName("Users named by id in the request")
  class UsersNamedById {

    // The sites that refuse when no named id is a member of the tenant (a schedule takes any list).
    static Stream<Arguments> refusedRows() {
      return Stream.of(Site.TARGET_TEAM, Site.DIRECT_INJECT)
          .flatMap(
              site ->
                  Stream.of(
                      Arguments.of(site, Route.TENANT, IdSet.ONLY_B),
                      Arguments.of(site, Route.PLAIN, IdSet.ONLY_B),
                      Arguments.of(site, Route.PLAIN, IdSet.ONLY_FORMER_MEMBER),
                      Arguments.of(site, Route.PLAIN, IdSet.UNKNOWN)));
    }

    static Stream<Arguments> droppedRows() {
      return Stream.concat(
          Arrays.stream(Site.values())
              .flatMap(
                  site ->
                      Stream.of(
                          Arguments.of(site, Route.TENANT, IdSet.MIXED),
                          Arguments.of(site, Route.PLAIN, IdSet.MIXED),
                          Arguments.of(site, Route.PLAIN, IdSet.WITH_FORMER_MEMBER))),
          Stream.of(Site.SCHEDULE_CREATE, Site.SCHEDULE_UPDATE)
              .flatMap(
                  site ->
                      Stream.of(
                          Arguments.of(site, Route.PLAIN, IdSet.ONLY_B),
                          Arguments.of(site, Route.PLAIN, IdSet.UNKNOWN))));
    }

    static Stream<Arguments> acceptedRows() {
      return Stream.concat(
          Arrays.stream(Site.values())
              .flatMap(
                  site ->
                      Stream.of(
                          Arguments.of(site, Route.TENANT, IdSet.MEMBER),
                          Arguments.of(site, Route.PLAIN, IdSet.MEMBER),
                          Arguments.of(site, Route.PLAIN, IdSet.BLANK_AND_DUPLICATE))),
          Stream.of(Site.SCHEDULE_CREATE, Site.SCHEDULE_UPDATE, Site.DIRECT_INJECT)
              .map(site -> Arguments.of(site, Route.PLAIN, IdSet.EMPTY)));
    }

    @ParameterizedTest(name = "{0} on the {1} route, ids: {2}")
    @MethodSource("refusedRows")
    @DisplayName("given_noMemberAmongIds_should_answer404AndWriteNothing")
    void given_noMemberAmongIds_should_answer404AndWriteNothing(Site site, Route route, IdSet ids)
        throws Exception {
      // Arrange: the user of B exists
      assertThat(userExists(memberOfB)).isTrue();

      // Act
      int status = send(site, route, idsOf(ids));

      // Assert: nothing is written and nothing is executed
      assertThat(status).isEqualTo(404);
      assertThat(linkRows(site, memberOfB)).isZero();
      assertThat(linkRows(site, formerMemberOfA)).isZero();
      assertThat(injectCountOfSimulation()).contains(0);
      verify(executor, never()).directExecute(any());
    }

    @ParameterizedTest(name = "{0} on the {1} route, ids: {2}")
    @MethodSource("droppedRows")
    @DisplayName("given_membersAndNonMembers_should_linkOnlyTheMembers")
    void given_membersAndNonMembers_should_linkOnlyTheMembers(Site site, Route route, IdSet ids)
        throws Exception {
      // Arrange: the user of B exists
      assertThat(userExists(memberOfB)).isTrue();

      // Act
      int status = send(site, route, idsOf(ids));

      // Assert: the call succeeds, the members are linked and the others are not
      assertThat(status).isEqualTo(200);
      assertThat(linkRows(site, memberOfB)).isZero();
      assertThat(linkRows(site, formerMemberOfA)).isZero();
      assertThat(linkRows(site, memberOfA) > 0)
          .as("member of A linked")
          .isEqualTo(ids.namesMemberOfA);
    }

    @ParameterizedTest(name = "{0} on the {1} route, ids: {2}")
    @MethodSource("acceptedRows")
    @DisplayName("given_membersOfTenantA_should_linkThem")
    void given_membersOfTenantA_should_linkThem(Site site, Route route, IdSet ids)
        throws Exception {
      // Act
      int status = send(site, route, idsOf(ids));

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(linkRows(site, memberOfA) > 0)
          .as("member of A linked")
          .isEqualTo(ids.namesMemberOfA);
    }

    // The caller kind is set by the annotation, so the admin caller is its own method.
    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_adminCallerAndUserOfTenantBOnly_should_notLinkThem")
    void given_adminCallerAndUserOfTenantBOnly_should_notLinkThem() throws Exception {
      // Act
      int status = send(Site.SCHEDULE_CREATE, Route.TENANT, List.of(memberOfB));

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(linkRows(Site.SCHEDULE_CREATE, memberOfB)).isZero();
    }
  }

  @Nested
  @DisplayName("Recipients stored on a schedule")
  class StoredRecipients {

    @ParameterizedTest(name = "{0} route, ids sent: {1}")
    @CsvSource({
      "TENANT, STORED",
      "PLAIN, STORED",
      "PLAIN, OMITTED",
      "PLAIN, STORED_AND_MEMBER_OF_B"
    })
    @DisplayName("given_recipientNoLongerMember_should_dropThemOnUpdate")
    void given_recipientNoLongerMember_should_dropThemOnUpdate(Route route, SentRecipients sent)
        throws Exception {
      // Arrange: a stored recipient who left tenant A, and the stored list sent back with a rename
      String detached = createUserIn(tenantA);
      String scheduleId = createSchedule(route, List.of(memberOfA, detached));
      detach(detached, tenantA);

      // Act
      int status = updateSchedule(route, scheduleId, "renamed", recipientIdsOf(sent, detached));

      // Assert: the rename lands and the detached recipient is dropped
      assertThat(status).isEqualTo(200);
      assertThat(scheduleName(scheduleId)).contains("renamed");
      assertThat(linkRows(Site.SCHEDULE_CREATE, detached)).isZero();
      assertThat(linkRows(Site.SCHEDULE_CREATE, memberOfB)).isZero();
      assertThat(linkRows(Site.SCHEDULE_CREATE, memberOfA)).isEqualTo(1);
    }
  }

  @Nested
  @DisplayName("Team named by a run's target team")
  class TargetTeamOfAnotherTenant {

    @Test
    @DisplayName("given_teamOfTenantBAndCallerOfBothTenants_should_answer404AndWriteNothing")
    void given_teamOfTenantBAndCallerOfBothTenants_should_answer404AndWriteNothing()
        throws Exception {
      // Arrange: the caller is a manager in both tenants, the team belongs to B
      tenantHelper.grantCapabilitiesInTenant(tenantB, CAPABILITIES);
      String teamOfB = createTeamIn(tenantB);

      // Act
      int status = status(json(post(RUNS, runOfA), targetTeamInput(List.of(memberOfA), teamOfB)));

      // Assert: the team of B is found, with no simulation and no player
      assertThat(status).isEqualTo(404);
      assertThat(teamLinks(teamOfB)).contains(List.of(0, 0));
    }

    @Test
    @DisplayName("given_teamOfTenantAAndCallerOfBothTenants_should_addTheMemberToIt")
    void given_teamOfTenantAAndCallerOfBothTenants_should_addTheMemberToIt() throws Exception {
      // Arrange: the same caller, the team belongs to A
      tenantHelper.grantCapabilitiesInTenant(tenantB, CAPABILITIES);
      String teamOfA = createTeamIn(tenantA);

      // Act
      int status = status(json(post(RUNS, runOfA), targetTeamInput(List.of(memberOfA), teamOfA)));

      // Assert: the team of A is on the simulation and holds the member of A
      assertThat(status).isEqualTo(200);
      assertThat(teamLinks(teamOfA)).contains(List.of(1, 1));
    }
  }

  // -- Requests --

  private List<String> idsOf(IdSet ids) {
    return switch (ids) {
      case MEMBER -> List.of(memberOfA);
      case MIXED -> List.of(memberOfA, memberOfB);
      case WITH_FORMER_MEMBER -> List.of(memberOfA, formerMemberOfA);
      case BLANK_AND_DUPLICATE -> List.of(memberOfA, " ", memberOfA);
      case ONLY_B -> List.of(memberOfB);
      case ONLY_FORMER_MEMBER -> List.of(formerMemberOfA);
      case UNKNOWN -> List.of(UUID.randomUUID().toString());
      case EMPTY -> List.of();
    };
  }

  private List<String> recipientIdsOf(SentRecipients sent, String detached) {
    return switch (sent) {
      case STORED -> List.of(memberOfA, detached);
      case OMITTED -> null;
      case STORED_AND_MEMBER_OF_B -> List.of(memberOfA, detached, memberOfB);
    };
  }

  private int send(Site site, Route route, List<String> userIds) throws Exception {
    RequestBuilder request =
        switch (site) {
          case SCHEDULE_CREATE ->
              json(
                  post(route.schedules, args(route, reportingOfA)), scheduleInput("link", userIds));
          case SCHEDULE_UPDATE ->
              json(
                  put(
                      route.schedules + "/{scheduleId}",
                      args(route, reportingOfA, createSchedule(route, List.of()))),
                  scheduleInput("link", userIds));
          case TARGET_TEAM ->
              json(post(route.runs, args(route, runOfA)), targetTeamInput(userIds, null));
          case DIRECT_INJECT -> directInject(route, userIds);
        };
    return status(request);
  }

  private String createSchedule(Route route, List<String> userIds) throws Exception {
    String response =
        mvc.perform(
                json(
                    post(route.schedules, args(route, reportingOfA)),
                    scheduleInput("link", userIds)))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.reporting_schedule_id");
  }

  private int updateSchedule(Route route, String scheduleId, String name, List<String> ids)
      throws Exception {
    return status(
        json(
            put(route.schedules + "/{scheduleId}", args(route, reportingOfA, scheduleId)),
            scheduleInput(name, ids)));
  }

  private RequestBuilder directInject(Route route, List<String> userIds) {
    String input = asJsonString(InjectFixture.createDirectInjectInput(contractOfA, userIds));
    return multipart(route.simulations, args(route, simulationOfA))
        .file(
            new MockMultipartFile("input", "", MediaType.APPLICATION_JSON_VALUE, input.getBytes()))
        .file(new MockMultipartFile("file", "direct.txt", MediaType.TEXT_PLAIN_VALUE, new byte[0]))
        .accept(MediaType.APPLICATION_JSON)
        .with(csrf());
  }

  private ReportingScheduleInput scheduleInput(String name, List<String> userIds) {
    ReportingScheduleInput input = ReportingFixture.createDailyScheduleInput(name, "09:00");
    input.setRecipientUserIds(userIds);
    return input;
  }

  private AutonomousTargetTeamInput targetTeamInput(List<String> playerIds, String teamId) {
    AutonomousTargetTeamInput input = new AutonomousTargetTeamInput();
    input.setPlayerIds(playerIds);
    input.setTeamId(teamId);
    return input;
  }

  private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, Object body) {
    return request.contentType(MediaType.APPLICATION_JSON).content(asJsonString(body)).with(csrf());
  }

  private int status(RequestBuilder request) throws Exception {
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  // The path variables of a route: the tenant first on the tenant form.
  private Object[] args(Route route, Object... ids) {
    return route == Route.TENANT
        ? Stream.concat(Stream.of(tenantA), Arrays.stream(ids)).toArray()
        : ids;
  }

  // -- Seeding and reads: each in its own transaction, scoped to the tenants that own the rows --

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }

  private <T> T inBothTenants(Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenants(List.of(tenantA, tenantB)), work);
  }

  private String createUserIn(String tenantId) {
    String email = "link-" + UUID.randomUUID() + "@example.com";
    User user = UserFixture.getUser("Link", "User", email);
    user.setStatus((short) 1);
    String id = userRepository.save(user).getId();
    createdUsers.add(id);
    tenantHelper.attachUserToTenant(id, tenantId);
    return id;
  }

  private String createTeamIn(String tenantId) {
    String teamId =
        inTenant(
            tenantId,
            () ->
                teamComposer
                    .forTeam(TeamFixture.createTeamWithName("link-team"))
                    .withTenant(new Tenant(tenantId))
                    .persist()
                    .get()
                    .getId());
    createdTeams.add(teamId);
    return teamId;
  }

  private void detach(String userId, String tenantId) {
    tenantTx.execute(
        TxCtx.forTenant(tenantId), () -> tenantRepository.removeUserFromTenant(userId, tenantId));
  }

  private boolean userExists(String userId) {
    return inBothTenants(() -> userRepository.existsById(userId));
  }

  // The rows the act writes: the recipients, the players of the team and of the simulation, and,
  // for a direct execution (no per-user row), the users it is addressed to.
  private int linkRows(Site site, String userId) {
    return switch (site) {
      case SCHEDULE_CREATE, SCHEDULE_UPDATE ->
          (int) scheduleRecipientIds().stream().filter(userId::equals).count();
      case TARGET_TEAM ->
          inBothTenants(
              () ->
                  userRepository
                      .findById(userId)
                      .map(user -> user.getTeams().size() + user.getExerciseTeamUsers().size())
                      .orElseThrow());
      case DIRECT_INJECT ->
          (int) directExecutionRecipients().stream().filter(userId::equals).count();
    };
  }

  private List<String> scheduleRecipientIds() {
    return inTenant(
        tenantA,
        () ->
            reportingScheduleRepository.findAllByReportingId(reportingOfA).stream()
                .flatMap(schedule -> schedule.getRecipientUsers().stream())
                .map(User::getId)
                .toList());
  }

  private Optional<String> scheduleName(String scheduleId) {
    return inTenant(
        tenantA,
        () ->
            reportingScheduleRepository
                .findByIdAndTenantId(scheduleId, tenantA)
                .map(schedule -> schedule.getName()));
  }

  // Empty when the simulation is not found, so a read that misses it never passes as "no inject".
  private Optional<Integer> injectCountOfSimulation() {
    return inTenant(
        tenantA,
        () ->
            exerciseRepository
                .findById(simulationOfA)
                .map(exercise -> exercise.getInjects().size()));
  }

  // The simulations and the players of a team, read where both tenants are visible.
  private Optional<List<Integer>> teamLinks(String teamId) {
    return inBothTenants(
        () ->
            teamRepository
                .findById(teamId)
                .map(team -> List.of(team.getExercises().size(), team.getUsers().size())));
  }

  // The users the direct executions recorded by the spy during this test are addressed to.
  private List<String> directExecutionRecipients() {
    return mockingDetails(executor).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().equals("directExecute"))
        .map(invocation -> invocation.<ExecutableInject>getArgument(0))
        .flatMap(executable -> executable.getUsers().stream())
        .map(ExecutionContext::getUser)
        .map(user -> user.getId())
        .toList();
  }
}

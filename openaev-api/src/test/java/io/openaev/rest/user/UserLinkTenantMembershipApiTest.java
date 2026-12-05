package io.openaev.rest.user;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.ExerciseFixture.createDefaultExercise;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Injector;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.inject.form.DirectInjectInput;
import io.openaev.rest.reporting.ReportingService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/**
 * The users named by id in a request are linked only when they are members of the tenant of the
 * object written: the recipients of a report schedule, the players of a run's target team, and the
 * users of a directly executed inject. A user who is not a member of that tenant answers 404, as an
 * unknown id does, and nothing is written.
 *
 * <p>Not transactional: the refusals roll back inside the request, and the rows are read with an
 * unscoped {@link JdbcTemplate}. The caller is a member of tenant A only, holding the capabilities
 * of a seeded manager.
 */
@WithMockUser(isAdmin = false)
@DisplayName("users named by id are linked only when they are members of the tenant written")
class UserLinkTenantMembershipApiTest extends IntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String REPORTINGS = "/api/reportings/{reportingId}/schedules";
  private static final String TENANT_REPORTINGS =
      TENANT_PREFIX + "/reportings/{reportingId}/schedules";
  private static final String RUNS = "/api/autonomous-runs/{runId}/target-teams";
  private static final String TENANT_RUNS = TENANT_PREFIX + "/autonomous-runs/{runId}/target-teams";
  private static final String SIMULATIONS = "/api/exercises/{simulationId}/inject";
  private static final String TENANT_SIMULATIONS =
      TENANT_PREFIX + "/exercises/{simulationId}/inject";

  private static final Set<Capability> CAPABILITIES =
      Set.of(
          Capability.MANAGE_REPORTINGS, Capability.LAUNCH_ASSESSMENT, Capability.ACCESS_ASSESSMENT);

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private ReportingService reportingService;

  // The run route is EE-gated; the mock's license checks default to "active" (Mockito false).
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantA;
  private String tenantB;
  private String memberOfA;
  private String memberOfB;
  private String reportingOfA;
  private String runOfA;
  private String simulationOfA;
  private String contractOfA;
  private String teamOfB;

  @BeforeEach
  void seedTwoTenantsAndOneUserInEach() throws Exception {
    // Arrange: the caller belongs to tenant A only
    tenantA = tenantHelper.createTenantWithCapabilities("link-a", CAPABILITIES).getId();
    tenantB = tenantHelper.createTenant("link-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    memberOfA = insertUserIn(tenantA);
    memberOfB = insertUserIn(tenantB);
    simulationOfA =
        tenantTx.execute(
            TxCtx.forTenant(tenantA),
            () -> {
              Exercise exercise = createDefaultExercise();
              exercise.setTenant(new Tenant(tenantA));
              return exerciseRepository.save(exercise).getId();
            });
    contractOfA =
        tenantTx.execute(
            TxCtx.forTenant(tenantA),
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
    reportingOfA = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO reportings (reporting_id, reporting_name, reporting_context_type, tenant_id)"
            + " VALUES (?, 'link-reporting', 'PLATFORM', ?)",
        reportingOfA,
        tenantA);
    runOfA = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO autonomous_runs (autonomous_run_id, tenant_id, autonomous_run_objective,"
            + " autonomous_run_status, autonomous_run_simulation_id)"
            + " VALUES (?, ?, 'link objective', 'RUNNING', ?)",
        runOfA,
        tenantA,
        simulationOfA);
  }

  @AfterEach
  void deleteTheTenantsAndTheirUsers() {
    // The schedules and the reporting go with the tenant (ON DELETE CASCADE on reportings and
    // reporting_schedules); the team of B is removed here.
    jdbc.update("DELETE FROM injects WHERE inject_exercise = ?", simulationOfA);
    jdbc.update("DELETE FROM teams WHERE team_id = ?", teamOfB);
    injectorContractComposer.reset();
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
    jdbc.update("DELETE FROM users WHERE user_id IN (?, ?)", memberOfA, memberOfB);
  }

  private static final List<String> SITES =
      List.of("scheduleCreate", "scheduleUpdate", "targetTeam", "directInject");

  static Stream<Arguments> refusedRows() {
    return SITES.stream()
        .flatMap(
            site ->
                Stream.of(
                    Arguments.of(site, "tenant", "onlyB"),
                    Arguments.of(site, "plain", "onlyB"),
                    Arguments.of(site, "plain", "mixed"),
                    Arguments.of(site, "plain", "unknown")));
  }

  static Stream<Arguments> acceptedRows() {
    return Stream.concat(
        SITES.stream()
            .flatMap(
                site ->
                    Stream.of(
                        Arguments.of(site, "tenant", "member"),
                        Arguments.of(site, "plain", "member"),
                        Arguments.of(site, "plain", "blankAndDuplicate"))),
        Stream.of(
            Arguments.of("scheduleCreate", "plain", "empty"),
            Arguments.of("scheduleUpdate", "plain", "empty"),
            Arguments.of("directInject", "plain", "empty")));
  }

  @ParameterizedTest(name = "{0} on the {1} route, ids: {2}")
  @MethodSource("refusedRows")
  @DisplayName("given_idsOutsideTenantA_should_answer404AndWriteNothing")
  void given_idsOutsideTenantA_should_answer404AndWriteNothing(String site, String form, String ids)
      throws Exception {
    // Arrange: the user of B exists
    assertThat(count("SELECT count(*) FROM users WHERE user_id = ?", memberOfB)).isEqualTo(1);
    List<String> userIds =
        switch (ids) {
          case "mixed" -> List.of(memberOfA, memberOfB);
          case "unknown" -> List.of(UUID.randomUUID().toString());
          default -> List.of(memberOfB);
        };

    // Act
    int status = send(site, form, userIds);

    // Assert: nothing is written, the member of A named next to the others is not linked either
    assertThat(status).isEqualTo(404);
    assertThat(linkRows(site, memberOfB)).isZero();
    assertThat(linkRows(site, memberOfA)).isZero();
  }

  @ParameterizedTest(name = "{0} on the {1} route, ids: {2}")
  @MethodSource("acceptedRows")
  @DisplayName("given_membersOfTenantA_should_linkThem")
  void given_membersOfTenantA_should_linkThem(String site, String form, String ids)
      throws Exception {
    // Act
    int status =
        send(
            site,
            form,
            switch (ids) {
              case "empty" -> List.of();
              case "blankAndDuplicate" -> List.of(memberOfA, " ", memberOfA);
              default -> List.of(memberOfA);
            });

    // Assert
    assertThat(status).isEqualTo(200);
    if (!"empty".equals(ids)) {
      assertThat(linkRows(site, memberOfA)).isPositive();
    }
  }

  @ParameterizedTest(name = "{0} route, a new id: {1}")
  @CsvSource({
    "tenant, none, 200",
    "plain, none, 200",
    "plain, omitted, 200",
    "plain, memberOfB, 404"
  })
  @DisplayName("given_recipientNoLongerMember_should_dropThemOnUpdateAndRefuseNewNonMembers")
  void given_recipientNoLongerMember_should_dropThemOnUpdateAndRefuseNewNonMembers(
      String form, String added, int expectedStatus) throws Exception {
    // Arrange: a stored recipient who left tenant A, and the stored list sent back with a rename
    String detached = insertUserIn(tenantA);
    boolean tenantForm = "tenant".equals(form);
    String scheduleId = createSchedule(tenantForm, List.of(memberOfA, detached));
    jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", detached);
    List<String> ids =
        "omitted".equals(added)
            ? null
            : "none".equals(added)
                ? List.of(memberOfA, detached)
                : List.of(memberOfA, detached, memberOfB);

    // Act
    int status = updateSchedule(tenantForm, scheduleId, "renamed", ids);

    // Assert: a rename lands and the detached recipient is dropped; a new non-member changes
    // nothing
    assertThat(status).isEqualTo(expectedStatus);
    assertThat(
            jdbc.queryForObject(
                "SELECT reporting_schedule_name FROM reporting_schedules"
                    + " WHERE reporting_schedule_id = ?",
                String.class,
                scheduleId))
        .isEqualTo(expectedStatus == 200 ? "renamed" : "link");
    assertThat(linkRows("scheduleCreate", detached)).isEqualTo(expectedStatus == 200 ? 0 : 1);
    assertThat(linkRows("scheduleCreate", memberOfB)).isZero();
    assertThat(linkRows("scheduleCreate", memberOfA)).isEqualTo(1);
    jdbc.update("DELETE FROM users WHERE user_id = ?", detached);
  }

  @Test
  @DisplayName("given_recipientNoLongerMember_should_beNamedForTheSend")
  void given_recipientNoLongerMember_should_beNamedForTheSend() {
    // Arrange: one recipient who left tenant A, one who is a member
    String detached = insertUserIn(tenantA);
    jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", detached);

    // Act
    Set<String> outside =
        tenantTx.execute(
            TxCtx.forTenant(tenantA),
            () ->
                reportingService.recipientIdsOutsideTenant(
                    tenantA, List.of(userWithId(memberOfA), userWithId(detached))));

    // Assert
    assertThat(outside).containsExactly(detached);
    jdbc.update("DELETE FROM users WHERE user_id = ?", detached);
  }

  @Test
  @DisplayName("given_teamOfTenantBAndCallerOfBothTenants_should_answer404AndWriteNothing")
  void given_teamOfTenantBAndCallerOfBothTenants_should_answer404AndWriteNothing()
      throws Exception {
    // Arrange: the caller is a manager in both tenants, the team belongs to B
    tenantHelper.grantCapabilitiesInTenant(tenantB, CAPABILITIES);
    teamOfB = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO teams (team_id, team_name, tenant_id) VALUES (?, 'link-team', ?)",
        teamOfB,
        tenantB);

    // Act
    int status =
        mvc.perform(
                post(RUNS, runOfA)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"player_ids\":[\"" + memberOfA + "\"],\"team_id\":\"" + teamOfB + "\"}")
                    .with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();

    // Assert
    assertThat(status).isEqualTo(404);
    assertThat(count("SELECT count(*) FROM exercises_teams WHERE team_id = ?", teamOfB)).isZero();
    assertThat(count("SELECT count(*) FROM users_teams WHERE team_id = ?", teamOfB)).isZero();
  }

  // The caller kind is set by the annotation, so the admin caller is its own method.
  @Test
  @WithMockUser(isAdmin = true)
  @DisplayName("given_adminCallerAndUserOfTenantBOnly_should_answer404AndWriteNothing")
  void given_adminCallerAndUserOfTenantBOnly_should_answer404AndWriteNothing() throws Exception {
    // Act
    int status = send("scheduleCreate", "tenant", List.of(memberOfB));

    // Assert
    assertThat(status).isEqualTo(404);
    assertThat(linkRows("scheduleCreate", memberOfB)).isZero();
  }

  private int send(String site, String form, List<String> userIds) throws Exception {
    boolean tenantForm = "tenant".equals(form);
    RequestBuilder request =
        switch (site) {
          case "scheduleCreate" ->
              post(tenantForm ? TENANT_REPORTINGS : REPORTINGS, args(tenantForm, reportingOfA))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(scheduleBody("link", userIds))
                  .with(csrf());
          case "scheduleUpdate" ->
              put(
                      (tenantForm ? TENANT_REPORTINGS : REPORTINGS) + "/{scheduleId}",
                      args(tenantForm, reportingOfA, createSchedule(tenantForm, List.of())))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(scheduleBody("link", userIds))
                  .with(csrf());
          case "targetTeam" ->
              post(tenantForm ? TENANT_RUNS : RUNS, args(tenantForm, runOfA))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"player_ids\":" + asJsonString(userIds) + "}")
                  .with(csrf());
          case "directInject" -> directInject(tenantForm, userIds);
          default -> throw new IllegalArgumentException(site);
        };
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  private Object[] args(boolean tenantForm, Object... ids) {
    if (!tenantForm) {
      return ids;
    }
    Object[] withTenant = new Object[ids.length + 1];
    withTenant[0] = tenantA;
    System.arraycopy(ids, 0, withTenant, 1, ids.length);
    return withTenant;
  }

  private RequestBuilder directInject(boolean tenantForm, List<String> userIds) throws Exception {
    DirectInjectInput input = new DirectInjectInput();
    input.setTitle("direct inject membership");
    input.setInjectorContract(contractOfA);
    input.setContent(MAPPER.createObjectNode());
    input.setUserIds(userIds);
    return multipart(tenantForm ? TENANT_SIMULATIONS : SIMULATIONS, args(tenantForm, simulationOfA))
        .file(
            new MockMultipartFile(
                "input", "", MediaType.APPLICATION_JSON_VALUE, asJsonString(input).getBytes()))
        .file(new MockMultipartFile("file", "direct.txt", MediaType.TEXT_PLAIN_VALUE, new byte[0]))
        .accept(MediaType.APPLICATION_JSON)
        .with(csrf());
  }

  private String createSchedule(boolean tenantForm, List<String> userIds) throws Exception {
    String response =
        mvc.perform(
                post(tenantForm ? TENANT_REPORTINGS : REPORTINGS, args(tenantForm, reportingOfA))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(scheduleBody("link", userIds))
                    .with(csrf()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.reporting_schedule_id");
  }

  private int updateSchedule(boolean tenantForm, String scheduleId, String name, List<String> ids)
      throws Exception {
    return mvc.perform(
            put(
                    (tenantForm ? TENANT_REPORTINGS : REPORTINGS) + "/{scheduleId}",
                    args(tenantForm, reportingOfA, scheduleId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(scheduleBody(name, ids))
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private String scheduleBody(String name, List<String> userIds) {
    return "{\"reporting_schedule_name\":\""
        + name
        + "\",\"reporting_schedule_period\":\"DAY\","
        + "\"reporting_schedule_time\":\"09:00\""
        + (userIds == null
            ? ""
            : ",\"reporting_schedule_recipient_users\":" + asJsonString(userIds))
        + "}";
  }

  private static User userWithId(String id) {
    User user = new User();
    user.setId(id);
    return user;
  }

  // The rows the act writes: the recipients, the players of the team and of the simulation, and
  // the inject (a direct execution records no per-user link, only the inject it creates).
  private int linkRows(String site, String userId) {
    return switch (site) {
      case "scheduleCreate", "scheduleUpdate" ->
          count("SELECT count(*) FROM reporting_schedules_users WHERE user_id = ?", userId);
      case "targetTeam" ->
          count("SELECT count(*) FROM users_teams WHERE user_id = ?", userId)
              + count("SELECT count(*) FROM exercises_teams_users WHERE user_id = ?", userId);
      default -> count("SELECT count(*) FROM injects WHERE inject_exercise = ?", simulationOfA);
    };
  }

  private int count(String sql, String arg) {
    return jdbc.queryForObject(sql, Integer.class, arg);
  }

  private String insertUserIn(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO users (user_id, user_email, user_admin, user_status)"
            + " VALUES (?, ?, false, 1)",
        id,
        "link-" + id + "@example.com");
    jdbc.update("INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?)", id, tenantId);
    return id;
  }
}

package io.openaev.rest.grant;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The lists of a caller that holds no capability on a resource, and reads it only through a grant.
 * A grant counts in the tenant of the group that holds it: with a scope of tenants A and B, a row
 * of a tenant is listed for a grant held through a group of that tenant or through a platform
 * group, and not for a grant held through a group of the other tenant.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Lists filtered by grant, in a scope of several tenants")
class GrantListFilterTenantScopeTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";
  private static final String CASES =
      "io.openaev.rest.grant.GrantListFilterTenantScopeTest#holdersAndRows";

  /** The tenant of the row a grant is on. */
  enum Row {
    A,
    B
  }

  /** The group a grant is held through: a group of a tenant, or a platform group. */
  enum Holder {
    GROUP_OF_A(Row.A),
    GROUP_OF_B(Row.B),
    PLATFORM_GROUP(null);

    private final Row tenant;

    Holder(Row tenant) {
      this.tenant = tenant;
    }

    boolean countsFor(Row row) {
      return tenant == null || tenant == row;
    }
  }

  static Stream<Arguments> holdersAndRows() {
    return Arrays.stream(Holder.values())
        .flatMap(holder -> Arrays.stream(Row.values()).map(row -> Arguments.of(holder, row)));
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private PayloadService payloadService;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    payloadComposer.reset();
    teamComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("grant-list-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("grant-list-b").getId();
  }

  @Nested
  @DisplayName("Scenario search")
  class ScenarioSearch {

    @ParameterizedTest(name = "grant held through {0}, scenario of {1}")
    @MethodSource(CASES)
    @DisplayName("given a grant on a scenario, should list it only for a group of its tenant")
    void given_grantOnScenario_should_listItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      String id = scenarioOf(row).getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act
      ResultActions result = inBothTenants(post(SCENARIO_URI + "/search"), searchInput());

      // Assert
      assertListed(result, "$.content[?(@.scenario_id == '" + id + "')]", holder.countsFor(row));
    }
  }

  @Nested
  @DisplayName("Simulation search")
  class SimulationSearch {

    @ParameterizedTest(name = "grant held through {0}, simulation of {1}")
    @MethodSource(CASES)
    @DisplayName("given a grant on a simulation, should list it only for a group of its tenant")
    void given_grantOnSimulation_should_listItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      String id = simulationOf(row).getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.SIMULATION);

      // Act
      ResultActions result = inBothTenants(post(EXERCISE_URI + "/search"), searchInput());

      // Assert
      assertListed(result, "$.content[?(@.exercise_id == '" + id + "')]", holder.countsFor(row));
    }
  }

  @Nested
  @DisplayName("Atomic testing search")
  class AtomicTestingSearch {

    @ParameterizedTest(name = "grant held through {0}, atomic testing of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on an atomic testing, should list it only for a group of its tenant")
    void given_grantOnAtomicTesting_should_listItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      String id = injectOf(row, null, null, null).getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);

      // Act
      ResultActions result = inBothTenants(post(ATOMIC_TESTING_URI + "/search"), searchInput());

      // Assert
      assertListed(result, "$.content[?(@.inject_id == '" + id + "')]", holder.countsFor(row));
    }
  }

  @Nested
  @DisplayName("Injects played by a team")
  class InjectSearch {

    @ParameterizedTest(name = "grant held through {0}, atomic testing of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on an atomic testing, should list it only for a group of its tenant")
    void given_grantOnAtomicTesting_should_listItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      Team team = teamOf(row);
      String id = injectOf(row, team, null, null).getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);

      // Act
      ResultActions result = searchInjectsOf(team);

      // Assert
      assertListed(result, "$.content[?(@.inject_id == '" + id + "')]", holder.countsFor(row));
    }

    @ParameterizedTest(name = "grant held through {0}, simulation of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on the simulation of an inject, should list it only for a group of its"
            + " tenant")
    void given_grantOnSimulationOfInject_should_listItOnlyForGroupOfItsTenant(
        Holder holder, Row row) throws Exception {
      // Arrange
      Team team = teamOf(row);
      Exercise simulation = simulationOf(row);
      String id = injectOf(row, team, null, simulation).getId();
      grantThrough(holder, simulation.getId(), Grant.GRANT_RESOURCE_TYPE.SIMULATION);

      // Act
      ResultActions result = searchInjectsOf(team);

      // Assert
      assertListed(result, "$.content[?(@.inject_id == '" + id + "')]", holder.countsFor(row));
    }

    private ResultActions searchInjectsOf(Team team) throws Exception {
      return inBothTenants(post(TEAM_URI + "/" + team.getId() + "/injects/search"), searchInput());
    }
  }

  /**
   * The payload search endpoint authorizes the caller in every tenant of its scope, so a caller
   * whose rights reach the grant lookup is stopped before it: the service is read directly.
   */
  @Nested
  @DisplayName("Payload search")
  class PayloadSearch {

    @ParameterizedTest(name = "grant held through {0}, payload of {1}")
    @MethodSource(CASES)
    @DisplayName("given a grant on a payload, should list it only for a group of its tenant")
    void given_grantOnPayload_should_listItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      Payload payload = PayloadFixture.createDefaultCommand();
      payload.setTenant(new Tenant(tenantOf(row)));
      String id = payloadComposer.forPayload(payload).persist().get().getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.PAYLOAD);
      TenantContext.clearCurrentTenant();

      // Act
      Page<Payload> result =
          payloadService.searchPayloads(
              TxCtx.forTenants(List.of(tenantA, tenantB)),
              PaginationFixture.getDefault().size(100).textSearch("").build());

      // Assert
      assertThat(result.getContent().stream().map(Payload::getId).toList())
          .matches(ids -> ids.contains(id) == holder.countsFor(row));
    }
  }

  @Nested
  @DisplayName("Inject export by id")
  class InjectExport {

    @ParameterizedTest(name = "grant held through {0}, atomic testing of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on an atomic testing, should export it only for a group of its tenant")
    void given_grantOnAtomicTesting_should_exportItOnlyForGroupOfItsTenant(Holder holder, Row row)
        throws Exception {
      // Arrange
      String id = injectOf(row, null, null, null).getId();
      grantThrough(holder, id, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);

      // Act
      ResultActions result = exportInject(id);

      // Assert
      assertExported(result, holder.countsFor(row));
    }

    @ParameterizedTest(name = "grant held through {0}, scenario of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on the scenario of an inject, should export it only for a group of its"
            + " tenant")
    void given_grantOnScenarioOfInject_should_exportItOnlyForGroupOfItsTenant(
        Holder holder, Row row) throws Exception {
      // Arrange
      Scenario scenario = scenarioOf(row);
      String id = injectOf(row, null, scenario, null).getId();
      grantThrough(holder, scenario.getId(), Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act
      ResultActions result = exportInject(id);

      // Assert
      assertExported(result, holder.countsFor(row));
    }

    @ParameterizedTest(name = "grant held through {0}, simulation of {1}")
    @MethodSource(CASES)
    @DisplayName(
        "given a grant on the simulation of an inject, should export it only for a group of its"
            + " tenant")
    void given_grantOnSimulationOfInject_should_exportItOnlyForGroupOfItsTenant(
        Holder holder, Row row) throws Exception {
      // Arrange
      Exercise simulation = simulationOf(row);
      String id = injectOf(row, null, null, simulation).getId();
      grantThrough(holder, simulation.getId(), Grant.GRANT_RESOURCE_TYPE.SIMULATION);

      // Act
      ResultActions result = exportInject(id);

      // Assert
      assertExported(result, holder.countsFor(row));
    }

    private ResultActions exportInject(String id) throws Exception {
      return inBothTenants(
          post(INJECT_URI + "/export"),
          asJsonString(Map.of("injects", List.of(Map.of("inject_id", id)))));
    }

    private void assertExported(ResultActions result, boolean exported) throws Exception {
      result.andExpect(exported ? status().isOk() : status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Shape of the grant lookups")
  class GrantLookupShape {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Searched.class)
    @DisplayName("given a grant filtered list, should look the grants up once per statement")
    void given_grantFilteredList_should_lookTheGrantsUpOncePerStatement(Searched searched)
        throws Exception {
      // Arrange
      String id = searched.persistInB(GrantListFilterTenantScopeTest.this);
      grantThrough(Holder.GROUP_OF_B, id, searched.resourceType);
      Logger sqlLogger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
      Level levelBefore = sqlLogger.getLevel();
      ListAppender<ILoggingEvent> statements = new ListAppender<>();
      sqlLogger.setLevel(Level.DEBUG);
      statements.start();
      sqlLogger.addAppender(statements);

      // Act
      try {
        searched.request(GrantListFilterTenantScopeTest.this, id);
      } finally {
        sqlLogger.detachAppender(statements);
        sqlLogger.setLevel(levelBefore);
      }

      // Assert
      Pattern outerAlias = Pattern.compile("(?i)\\bfrom\\s+" + searched.table + "\\s+(\\w+)");
      List<String> filters =
          statements.list.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .filter(sql -> outerAlias.matcher(sql).find())
              .filter(sql -> sql.toLowerCase(Locale.ROOT).contains("from grants"))
              .toList();
      assertThat(filters).as("the statement that filters %s by grant", searched.table).isNotEmpty();
      for (String sql : filters) {
        Matcher alias = outerAlias.matcher(sql);
        assertThat(alias.find()).isTrue();
        String outer = alias.group(1).toLowerCase(Locale.ROOT) + ".";
        List<String> lookups = grantSubqueries(sql);
        assertThat(lookups).as("grant lookups in %s", sql).isNotEmpty();
        assertThat(lookups)
            .as("grant lookups that refer to the %s row, in %s", searched.table, sql)
            .noneMatch(lookup -> lookup.contains(outer));
      }
    }
  }

  /** The lists whose grant lookups are read. */
  enum Searched {
    SCENARIOS("scenarios", Grant.GRANT_RESOURCE_TYPE.SCENARIO),
    SIMULATIONS("exercises", Grant.GRANT_RESOURCE_TYPE.SIMULATION),
    ATOMIC_TESTINGS("injects", Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);

    final String table;
    final Grant.GRANT_RESOURCE_TYPE resourceType;

    Searched(String table, Grant.GRANT_RESOURCE_TYPE resourceType) {
      this.table = table;
      this.resourceType = resourceType;
    }

    String persistInB(GrantListFilterTenantScopeTest test) {
      return switch (this) {
        case SCENARIOS -> test.scenarioOf(Row.B).getId();
        case SIMULATIONS -> test.simulationOf(Row.B).getId();
        case ATOMIC_TESTINGS -> test.injectOf(Row.B, null, null, null).getId();
      };
    }

    void request(GrantListFilterTenantScopeTest test, String id) throws Exception {
      switch (this) {
        case SCENARIOS ->
            test.inBothTenants(post(SCENARIO_URI + "/search"), searchInput())
                .andExpect(status().isOk());
        case SIMULATIONS ->
            test.inBothTenants(post(EXERCISE_URI + "/search"), searchInput())
                .andExpect(status().isOk());
        case ATOMIC_TESTINGS ->
            test.inBothTenants(
                    post(INJECT_URI + "/export"),
                    asJsonString(Map.of("injects", List.of(Map.of("inject_id", id)))))
                .andExpect(status().isOk());
      }
    }
  }

  // -- HELPERS --

  private String tenantOf(Row row) {
    return row == Row.A ? tenantA : tenantB;
  }

  private Scenario scenarioOf(Row row) {
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setTenant(new Tenant(tenantOf(row)));
    return scenarioComposer.forScenario(scenario).persist().get();
  }

  private Exercise simulationOf(Row row) {
    Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
    exercise.setTenant(new Tenant(tenantOf(row)));
    return exerciseComposer.forExercise(exercise).persist().get();
  }

  private Team teamOf(Row row) {
    Team team = TeamFixture.getDefaultTeam();
    team.setTenant(new Tenant(tenantOf(row)));
    return teamComposer.forTeam(team).persist().get();
  }

  /**
   * An inject of the tenant of {@code row}, played by {@code team} and attached to {@code scenario}
   * or to {@code simulation} when given: with none of them it is an atomic testing.
   */
  private Inject injectOf(Row row, Team team, Scenario scenario, Exercise simulation) {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTenant(new Tenant(tenantOf(row)));
    if (team != null) {
      inject.setTeams(new ArrayList<>(List.of(team)));
    }
    inject.setScenario(scenario);
    inject.setExercise(simulation);
    Inject saved = injectComposer.forInject(inject).persist().get();
    entityManager.flush();
    return saved;
  }

  private static void assertListed(ResultActions result, String row, boolean listed)
      throws Exception {
    result.andExpect(status().isOk());
    result.andExpect(listed ? jsonPath(row).isNotEmpty() : jsonPath(row).isEmpty());
  }

  /** The parenthesised subqueries of {@code sql} that read the grants table, in lower case. */
  private static List<String> grantSubqueries(String sql) {
    String lower = sql.toLowerCase(Locale.ROOT);
    List<String> subqueries = new ArrayList<>();
    for (int open = lower.indexOf("(select");
        open >= 0;
        open = lower.indexOf("(select", open + 1)) {
      int depth = 0;
      for (int i = open; i < lower.length(); i++) {
        char c = lower.charAt(i);
        depth += c == '(' ? 1 : c == ')' ? -1 : 0;
        if (depth == 0) {
          String subquery = lower.substring(open, i + 1);
          if (subquery.contains("from grants")) {
            subqueries.add(subquery);
          }
          break;
        }
      }
    }
    return subqueries;
  }

  private static String searchInput() {
    return asJsonString(PaginationFixture.getDefault().size(100).textSearch("").build());
  }

  /**
   * The non-prefixed route naming A and B. A fixture leaves a tenant on the test thread; production
   * starts a request with none.
   */
  private ResultActions inBothTenants(MockHttpServletRequestBuilder request, String body)
      throws Exception {
    TenantContext.clearCurrentTenant();
    return mvc.perform(
        request
            .header(TENANT_IDS_HEADER, tenantA + "," + tenantB)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .with(csrf()));
  }

  /** An observer grant on the resource, through a group the caller belongs to. */
  private void grantThrough(Holder holder, String resourceId, Grant.GRANT_RESOURCE_TYPE type) {
    Group group = TenantGroupFixture.getGroup("grant-list-" + UUID.randomUUID());
    switch (holder) {
      case GROUP_OF_A -> group.setTenant(new Tenant(tenantA));
      case GROUP_OF_B -> group.setTenant(new Tenant(tenantB));
      case PLATFORM_GROUP -> {
        group.setTenant(null);
        // The database accepts the write of a platform row in a platform-write transaction only
        setPlatformWrite("true");
      }
    }
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    Grant grant =
        grantRepository.save(Grant.of(Grant.GRANT_TYPE.OBSERVER, saved, resourceId, type));
    saved.getGrants().add(grant);
    groupRepository.save(saved);
    entityManager.flush();
    setPlatformWrite("");
    entityManager.clear();
  }

  private void setPlatformWrite(String value) {
    entityManager
        .createNativeQuery("SELECT set_config('app.platform_write', :value, true)")
        .setParameter("value", value)
        .getSingleResult();
  }
}

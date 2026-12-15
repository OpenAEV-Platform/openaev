package io.openaev.rest.inject;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.StatementCounter.fewestStatements;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Asset;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_STATUS;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.execution.ExecutionExecutorService;
import io.openaev.rest.inject.service.AssetToExecute;
import io.openaev.rest.inject.service.ResolvedAssetsToExecute;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutionTraceFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExecutionTraceComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The inject status a reader is shown, from the agents their clearance lets them see: the RED agent
 * succeeded, the GREEN one failed, so the stored verdict is PARTIAL. A GREEN reader sees only the
 * GREEN agent and reads ERROR; a RED reader sees both and reads the stored PARTIAL. Checked on the
 * atomic testings and on the simulation injects.
 *
 * <p>Markings are seeded with raw JDBC for the reason given in {@code AssetMarkingIsolationTest}.
 */
@Transactional
@TestPropertySource(properties = "openaev.marking.active-tables=assets")
@WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT})
@DisplayName("Inject status shown from the agents the reader can see")
class InjectVisibleStatusTest extends IntegrationTest {

  private static final String ATOMIC_TESTING_SEARCH_URI = ATOMIC_TESTING_URI + "/search";
  private static final String INJECT_STATUS_URI = INJECT_URI + "/status";
  private static final String INJECT_STATUS_ALL_TRACES_URI = INJECT_URI + "/status-all-traces";
  private static final int STATEMENT_COUNT_RUNS = 3;

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private ExecutionTraceComposer executionTraceComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @Autowired private ExecutionExecutorService executionExecutorService;
  // A mock, not a spy: isFeatureEnabled is @Cacheable, so a spy's stub goes through the cache
  @MockitoBean private PreviewFeatureService previewFeatureService;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private String userId;
  private Group group;
  private MarkingDefinition tlpGreen;
  private MarkingDefinition tlpRed;
  private final List<Endpoint> redEndpoints = new ArrayList<>();
  private final List<Endpoint> greenEndpoints = new ArrayList<>();

  @BeforeEach
  void seed() {
    // As the test properties: MARKING only
    when(previewFeatureService.isFeatureEnabled(any()))
        .thenAnswer(call -> call.getArgument(0) == PreviewFeature.MARKING);
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    injectComposer.reset();
    injectorContractComposer.reset();
    endpointComposer.reset();
    agentComposer.reset();
    attackPatternComposer.reset();
    injectExpectationComposer.reset();
    injectStatusComposer.reset();
    executionTraceComposer.reset();
    exerciseComposer.reset();
    redEndpoints.clear();
    greenEndpoints.clear();

    tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    userId = user.getId();
    tenantRepository.addUserToTenant(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, tenantId);

    tlpGreen = marking(60);
    tlpRed = marking(70);
    group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("visible-status-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);
    // The grants are raw JDBC: the group must be in the database, not just the persistence context
    entityManager.flush();
  }

  @Nested
  @DisplayName("with a TLP:GREEN clearance")
  class GreenReader {

    @BeforeEach
    void grantGreen() {
      grant(tlpGreen);
    }

    @Test
    @DisplayName("given the atomic testing list, should show the status of the GREEN agent only")
    void given_search_should_showTheVisibleStatus() throws Exception {
      // Arrange
      Inject inject = partialInjectOnRedAndGreen();

      // Act
      String response = search();

      // Assert
      assertThat(statusInPage(response, inject)).isEqualTo("ERROR");
    }

    @Test
    @DisplayName("given the atomic testing page, should show the status of the GREEN agent only")
    void given_atomicTesting_should_showTheVisibleStatus() throws Exception {
      // Arrange
      Inject inject = partialInjectOnRedAndGreen();

      // Act
      String response = getJson(ATOMIC_TESTING_URI + "/" + inject.getId());

      // Assert
      assertThat(JsonPath.<String>read(response, "$.inject_status.status_name")).isEqualTo("ERROR");
    }

    @Test
    @DisplayName("given the execution details, should show the status of the GREEN agent only")
    void given_injectStatus_should_showTheVisibleStatus() throws Exception {
      // Arrange
      Inject inject = partialInjectOnRedAndGreen();

      // Act
      String response = getJson(INJECT_STATUS_URI + "?injectId=" + inject.getId());

      // Assert
      assertThat(JsonPath.<String>read(response, "$.status_name")).isEqualTo("ERROR");
    }

    @Test
    @DisplayName("given every agent hidden, should show NOT_VISIBLE, not the outcome on them")
    void given_everyAgentHidden_should_showNotVisible() throws Exception {
      // Arrange: two RED agents, both succeeded
      Inject inject =
          injectWithRuns(
              InjectStatusFixture.createSuccessStatus(),
              List.of(
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete()),
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete())),
              null);

      // Act
      String page = search();
      String atomicTesting = getJson(ATOMIC_TESTING_URI + "/" + inject.getId());
      String injectStatus = getJson(INJECT_STATUS_URI + "?injectId=" + inject.getId());

      // Assert
      assertThat(statusInPage(page, inject)).isEqualTo("NOT_VISIBLE");
      assertThat(JsonPath.<String>read(atomicTesting, "$.inject_status.status_name"))
          .isEqualTo("NOT_VISIBLE");
      assertThat(JsonPath.<String>read(injectStatus, "$.status_name")).isEqualTo("NOT_VISIBLE");
    }

    @Test
    @DisplayName(
        "given the simulation injects, should show the status of the agents the reader sees")
    void given_simulationInjects_should_showTheVisibleStatus() throws Exception {
      // Arrange: a PARTIAL inject on RED and GREEN, and an inject that succeeded on two RED
      // agents, each in its own simulation
      ExerciseComposer.Composer simulation = simulation();
      Inject partial = partialInjectOnRedAndGreen(simulation);
      ExerciseComposer.Composer redSimulation = simulation();
      Inject onRedOnly =
          injectWithRuns(
              InjectStatusFixture.createSuccessStatus(),
              List.of(
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete()),
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete())),
              null,
              redSimulation);

      // Act
      String injects = getJson(simulationInjectsUri(simulation.get()));
      String redInjects = getJson(simulationInjectsUri(redSimulation.get()));
      String single = getJson(INJECT_URI + "/" + partial.getId());

      // Assert
      assertThat(statusInList(injects, partial)).isEqualTo("ERROR");
      assertThat(statusInList(redInjects, onRedOnly)).isEqualTo("NOT_VISIBLE");
      assertThat(JsonPath.<String>read(single, "$.inject_status.status_name")).isEqualTo("ERROR");
      assertThat(JsonPath.<String>read(single, "$.inject_title")).isEqualTo(partial.getTitle());
    }

    @Test
    @DisplayName(
        "given the simulation results by attack pattern, should keep the inject run on hidden agents"
            + " only, as NOT_VISIBLE and with no score")
    void given_resultsByAttackPattern_should_maskTheNotVisibleInjects() throws Exception {
      // Arrange: a PARTIAL inject on RED and GREEN, and a scored inject run on a RED agent only,
      // each in its own simulation
      ExerciseComposer.Composer simulation = simulation();
      Inject partial = partialInjectOnRedAndGreen(simulation);
      ExerciseComposer.Composer redSimulation = simulation();
      Inject onRedOnly = scoredInjectOnRedOnly(redSimulation);

      // Act
      String results = getJson(resultsByAttackPatternUri(simulation.get()));
      String redResults = getJson(resultsByAttackPatternUri(redSimulation.get()));

      // Assert
      assertThat(statusInResults(results, partial)).isEqualTo("ERROR");
      assertThat(injectIdsIn(redResults)).containsExactly(onRedOnly.getId());
      assertThat(statusInResults(redResults, onRedOnly)).isEqualTo("NOT_VISIBLE");
      assertThat(scoresInResults(redResults, onRedOnly)).isEmpty();
    }

    @Test
    @DisplayName("given a status set by hand, with no agent dispatched, should show it")
    void given_statusSetByHand_should_showTheStoredStatus() throws Exception {
      // Arrange: no trace for anyone, so nothing is hidden from this reader
      Inject inject = injectWithRuns(InjectStatusFixture.createSuccessStatus(), List.of(), null);

      // Act
      String page = search();

      // Assert
      assertThat(statusInPage(page, inject)).isEqualTo("EXECUTED");
    }

    @Test
    @DisplayName(
        "given an inject closed by the platform after a hidden success, should show NOT_VISIBLE:"
            + " the platform's global trace may cover the hidden target")
    void given_closedByPlatformAfterHiddenSuccess_should_showNotVisible() throws Exception {
      // Arrange: the RED agent succeeded, then the platform closed the inject with an error trace
      // of
      // its own: the stored verdict counts both
      InjectStatus status = InjectStatusFixture.createSuccessStatus();
      status.setName(ExecutionStatus.PARTIAL);
      Inject inject =
          injectWithRuns(
              status,
              List.of(new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete())),
              ExecutionTraceFixture.createDefaultExecutionTraceError());

      // Act
      String page = search();

      // Assert
      assertThat(statusInPage(page, inject)).isEqualTo("NOT_VISIBLE");
    }

    @Test
    @DisplayName(
        "given closed injects in the page, should recompute them in two queries, START and"
            + " COMPLETE")
    void given_closedInjects_should_recomputeInTwoQueries() throws Exception {
      // Arrange: the same page, only the stored statuses change between the reads, so the
      // difference is the recompute alone
      List<Inject> injects =
          List.of(
              partialInjectOnRedAndGreen(),
              partialInjectOnRedAndGreen(),
              partialInjectOnRedAndGreen());
      search();
      storeStatus(injects, "PENDING");
      long noneClosed = fewestStatements(entityManager, () -> searchUnchecked());
      storeStatus(injects.subList(0, 1), "PARTIAL");
      long oneClosed = fewestStatements(entityManager, () -> searchUnchecked());
      storeStatus(injects, "PARTIAL");

      // Act
      long threeClosed = fewestStatements(entityManager, () -> searchUnchecked());

      // Assert
      assertThat(oneClosed)
          .as("one START and one COMPLETE query for the closed injects")
          .isEqualTo(noneClosed + 2);
      assertThat(threeClosed)
          .as("the recompute must not scale with the closed rows")
          .isEqualTo(oneClosed);
    }
  }

  @Nested
  @DisplayName("with a TLP:RED clearance")
  class RedReader {

    @BeforeEach
    void grantRed() {
      grant(tlpRed);
    }

    @Test
    @DisplayName("given every agent visible, should show the stored PARTIAL everywhere")
    void given_everyAgentVisible_should_showTheStoredStatus() throws Exception {
      // Arrange
      Inject inject = partialInjectOnRedAndGreen();

      // Act
      String page = search();
      String atomicTesting = getJson(ATOMIC_TESTING_URI + "/" + inject.getId());
      String injectStatus = getJson(INJECT_STATUS_URI + "?injectId=" + inject.getId());

      // Assert
      assertThat(statusInPage(page, inject)).isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(atomicTesting, "$.inject_status.status_name"))
          .isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(injectStatus, "$.status_name")).isEqualTo("PARTIAL");
    }

    @Test
    @DisplayName("given RED agents only, should show their outcome")
    void given_redAgentsOnly_should_showTheStoredStatus() throws Exception {
      // Arrange
      Inject inject =
          injectWithRuns(
              InjectStatusFixture.createSuccessStatus(),
              List.of(
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete()),
                  new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete())),
              null);

      // Act
      String page = search();

      // Assert
      assertThat(statusInPage(page, inject)).isEqualTo("EXECUTED");
    }

    @Test
    @DisplayName("given the simulation injects, should show the stored PARTIAL")
    void given_simulationInjects_should_showTheStoredStatus() throws Exception {
      // Arrange
      ExerciseComposer.Composer simulation = simulation();
      Inject inject = partialInjectOnRedAndGreen(simulation);

      // Act
      String injects = getJson(simulationInjectsUri(simulation.get()));
      String single = getJson(INJECT_URI + "/" + inject.getId());

      // Assert
      assertThat(statusInList(injects, inject)).isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(single, "$.inject_status.status_name")).isEqualTo("PARTIAL");
    }

    @Test
    @DisplayName(
        "given the simulation results by attack pattern, should show the RED-only inject with its"
            + " score")
    void given_resultsByAttackPattern_should_showTheRedOnlyInject() throws Exception {
      // Arrange
      ExerciseComposer.Composer simulation = simulation();
      Inject onRedOnly = scoredInjectOnRedOnly(simulation);

      // Act
      String results = getJson(resultsByAttackPatternUri(simulation.get()));

      // Assert
      assertThat(statusInResults(results, onRedOnly)).isEqualTo("EXECUTED");
      assertThat(scoresInResults(results, onRedOnly)).isNotEmpty();
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT, Capability.MANAGE_ASSESSMENT})
    @DisplayName("given NOT_VISIBLE set by hand, should refuse it and keep the stored status")
    void given_notVisibleSetByHand_should_refuseIt() throws Exception {
      // Arrange
      ExerciseComposer.Composer simulation = simulation();
      Inject inject = partialInjectOnRedAndGreen(simulation);

      // Act
      mvc.perform(
              post(simulationInjectsUri(simulation.get()) + "/" + inject.getId() + "/status")
                  .content(asJsonString(Map.of("status", "NOT_VISIBLE")))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // Assert
          .andExpect(status().isBadRequest());
      assertThat(
              jdbc.queryForObject(
                  "SELECT status_name FROM injects_statuses WHERE status_inject = ?",
                  String.class,
                  inject.getId()))
          .isEqualTo("PARTIAL");
    }
  }

  @Nested
  @DisplayName("with the MARKING preview feature off")
  class MarkingOff {

    @BeforeEach
    void turnMarkingOff() {
      grant(tlpGreen);
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
    }

    @Test
    @DisplayName("given a status its traces do not explain, should show the stored one everywhere")
    void given_markingOff_should_showTheStoredStatus() throws Exception {
      // Arrange
      Inject atomicTesting = partialInjectWithOneTrace(null);
      ExerciseComposer.Composer simulation = simulation();
      Inject simulationInject = partialInjectWithOneTrace(simulation);

      // Act
      String page = search();
      String atomicTestingPage = getJson(ATOMIC_TESTING_URI + "/" + atomicTesting.getId());
      String injectStatus = getJson(INJECT_STATUS_URI + "?injectId=" + atomicTesting.getId());
      String simulationInjects = getJson(simulationInjectsUri(simulation.get()));
      String single = getJson(INJECT_URI + "/" + simulationInject.getId());

      // Assert
      assertThat(statusInPage(page, atomicTesting)).isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(atomicTestingPage, "$.inject_status.status_name"))
          .isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(injectStatus, "$.status_name")).isEqualTo("PARTIAL");
      assertThat(statusInList(simulationInjects, simulationInject)).isEqualTo("PARTIAL");
      assertThat(JsonPath.<String>read(single, "$.inject_status.status_name")).isEqualTo("PARTIAL");
    }

    @Test
    @DisplayName("given closed injects in the page, should run no recompute query")
    void given_closedInjects_should_runNoRecomputeQuery() throws Exception {
      // Arrange: the same page, only the stored statuses change between the reads
      List<Inject> injects = List.of(partialInjectOnRedAndGreen(), partialInjectOnRedAndGreen());
      search();
      storeStatus(injects, "PENDING");
      long noneClosed = fewestStatements(entityManager, () -> searchUnchecked());
      storeStatus(injects, "PARTIAL");

      // Act
      long closed = fewestStatements(entityManager, () -> searchUnchecked());

      // Assert
      assertThat(closed).as("no query for the closed injects").isEqualTo(noneClosed);
    }
  }

  @Nested
  @DisplayName("the status matrix, read by a TLP:GREEN then a TLP:RED clearance")
  class StatusMatrix {

    /** An agent dispatched on a GREEN or RED endpoint, with its COMPLETE trace (null: none). */
    record Target(boolean red, ExecutionTraceStatus complete) {}

    /**
     * One row: the stored status, the dispatched agents, the COMPLETE traces with no agent (an
     * endpoint without agent, the platform), and what each clearance reads.
     */
    record Row(
        String name,
        ExecutionStatus stored,
        List<Target> targets,
        List<ExecutionTraceStatus> withoutAgent,
        boolean markingOff,
        String green,
        String red) {

      @Override
      public String toString() {
        return name;
      }
    }

    static Stream<Row> rows() {
      Target greenExecuted = new Target(false, ExecutionTraceStatus.EXECUTED);
      Target greenError = new Target(false, ExecutionTraceStatus.ERROR);
      Target redExecuted = new Target(true, ExecutionTraceStatus.EXECUTED);
      Target redError = new Target(true, ExecutionTraceStatus.ERROR);
      return Stream.of(
          new Row(
              "1. both agents succeed",
              ExecutionStatus.EXECUTED,
              List.of(greenExecuted, redExecuted),
              List.of(),
              false,
              "EXECUTED",
              "EXECUTED"),
          new Row(
              "2. GREEN fails, RED succeeds",
              ExecutionStatus.PARTIAL,
              List.of(greenError, redExecuted),
              List.of(),
              false,
              "ERROR",
              "PARTIAL"),
          new Row(
              "3. GREEN succeeds, RED fails",
              ExecutionStatus.PARTIAL,
              List.of(greenExecuted, redError),
              List.of(),
              false,
              "EXECUTED",
              "PARTIAL"),
          new Row(
              "4. GREEN agent inactive, RED succeeds",
              ExecutionStatus.EXECUTED,
              List.of(new Target(false, ExecutionTraceStatus.AGENT_INACTIVE), redExecuted),
              List.of(),
              false,
              "NOT_VISIBLE",
              "EXECUTED"),
          new Row(
              "5. RED agent only",
              ExecutionStatus.EXECUTED,
              List.of(redExecuted),
              List.of(),
              false,
              "NOT_VISIBLE",
              "EXECUTED"),
          new Row(
              "6. RED agent and a GREEN endpoint without agent",
              ExecutionStatus.EXECUTED,
              List.of(redExecuted),
              List.of(ExecutionTraceStatus.ASSET_AGENTLESS),
              false,
              "NOT_VISIBLE",
              "EXECUTED"),
          new Row(
              "7. GREEN agent fails and a RED endpoint without agent",
              ExecutionStatus.ERROR,
              List.of(greenError),
              List.of(ExecutionTraceStatus.ASSET_AGENTLESS),
              false,
              "ERROR",
              "ERROR"),
          new Row(
              "8. endpoints without agent only",
              ExecutionStatus.ERROR,
              List.of(),
              List.of(ExecutionTraceStatus.ASSET_AGENTLESS, ExecutionTraceStatus.ASSET_AGENTLESS),
              false,
              "ERROR",
              "ERROR"),
          new Row(
              "9. launcher not cleared for the RED agent",
              ExecutionStatus.EXECUTED,
              List.of(
                  greenExecuted, new Target(true, ExecutionTraceStatus.ASSET_CLEARANCE_RESTRICTED)),
              List.of(),
              false,
              "EXECUTED",
              "EXECUTED"),
          new Row(
              "10. dispatch to the executor fails",
              ExecutionStatus.ERROR,
              List.of(greenError, redError),
              List.of(ExecutionTraceStatus.ERROR),
              false,
              "ERROR",
              "ERROR"),
          new Row(
              "11. still pending",
              ExecutionStatus.PENDING,
              List.of(new Target(false, null), new Target(true, null)),
              List.of(),
              false,
              "PENDING",
              "PENDING"),
          new Row(
              "12. MARKING off",
              ExecutionStatus.PARTIAL,
              List.of(greenError, redExecuted),
              List.of(),
              true,
              "PARTIAL",
              "PARTIAL"),
          new Row(
              "13. platform error after a hidden success",
              ExecutionStatus.PARTIAL,
              List.of(redExecuted),
              List.of(ExecutionTraceStatus.ERROR),
              false,
              "NOT_VISIBLE",
              "PARTIAL"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    @DisplayName("given each row, should show each clearance its status")
    void given_row_should_showEachClearanceItsStatus(Row row) throws Exception {
      // Arrange
      if (row.markingOff()) {
        when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
      }
      InjectStatus status = InjectStatusFixture.createSuccessStatus();
      status.setName(row.stored());
      Inject inject =
          injectWithTraces(
              status,
              row.targets().stream()
                  .map(
                      target ->
                          new Run(
                              target.red() ? tlpRed : tlpGreen,
                              target.complete() == null
                                  ? null
                                  : ExecutionTraceFixture.createExecutionTraceComplete(
                                      target.complete())))
                  .toList(),
              row.withoutAgent().stream()
                  .map(ExecutionTraceFixture::createExecutionTraceComplete)
                  .toList(),
              null);

      // Act
      grant(tlpGreen);
      String greenPage = search();
      grant(tlpRed);
      String redPage = search();

      // Assert
      assertThat(statusInPage(greenPage, inject)).as("GREEN clearance").isEqualTo(row.green());
      assertThat(statusInPage(redPage, inject)).as("RED clearance").isEqualTo(row.red());
    }
  }

  @Nested
  @DisplayName("an injector on assets, read by a TLP:GREEN then a TLP:RED clearance")
  class InjectorTargets {

    /**
     * The assets sent to the injector and those refused to the launcher, each RED or not, and
     * whether the injector is still running.
     */
    record Row(
        String name,
        List<Boolean> sentRed,
        List<Boolean> refusedRed,
        boolean inFlight,
        String green,
        String red,
        boolean greenGetsOutput) {

      @Override
      public String toString() {
        return name;
      }
    }

    static Stream<Row> rows() {
      return Stream.of(
          new Row(
              "1. GREEN and RED assets",
              List.of(false, true),
              List.of(),
              false,
              "NOT_VISIBLE",
              "EXECUTED",
              false),
          new Row(
              "2. GREEN asset only",
              List.of(false),
              List.of(),
              false,
              "EXECUTED",
              "EXECUTED",
              true),
          new Row(
              "3. RED asset only",
              List.of(true),
              List.of(),
              false,
              "NOT_VISIBLE",
              "EXECUTED",
              false),
          new Row(
              "4. launcher not cleared for the RED asset",
              List.of(false),
              List.of(true),
              false,
              "EXECUTED",
              "EXECUTED",
              true),
          new Row(
              "5. GREEN and RED assets, injector still running",
              List.of(false, true),
              List.of(),
              true,
              "PENDING",
              "PENDING",
              false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    @DisplayName(
        "given each row, should show each clearance its status, the injector's output only with"
            + " it, and the traces of the assets it sees")
    void given_row_should_showEachClearanceItsStatusAndOutput(Row row) throws Exception {
      // Arrange
      Inject inject = injectorInject(row.sentRed(), row.refusedRed(), row.inFlight());
      String details = INJECT_STATUS_URI + "?injectId=" + inject.getId();
      String log = INJECT_STATUS_ALL_TRACES_URI + "?injectId=" + inject.getId();
      String injectJson = INJECT_URI + "/" + inject.getId();
      List<Boolean> assetsRed =
          Stream.concat(row.sentRed().stream(), row.refusedRed().stream()).toList();
      long greenAssets = assetsRed.stream().filter(isRed -> !isRed).count();

      // Act
      grant(tlpGreen);
      String greenPage = search();
      String greenDetails = getJson(details);
      String greenLog = getJson(log);
      String greenInject = getJson(injectJson);
      // One session per request, as in production: not the traces the GREEN read loaded
      entityManager.clear();
      grant(tlpRed);
      String redPage = search();
      String redDetails = getJson(details);
      String redLog = getJson(log);
      String redInject = getJson(injectJson);

      // Assert
      assertThat(statusInPage(greenPage, inject)).as("GREEN clearance").isEqualTo(row.green());
      assertThat(statusInPage(redPage, inject)).as("RED clearance").isEqualTo(row.red());
      assertThat(JsonPath.<String>read(greenDetails, "$.status_name")).isEqualTo(row.green());
      assertThat(JsonPath.<String>read(redDetails, "$.status_name")).isEqualTo(row.red());
      // The injector's output covers every asset it was sent to, from the start of the run
      int greenOutput = row.greenGetsOutput() ? 1 : 0;
      assertThat(
              JsonPath.<List<String>>read(
                  greenDetails, "$.status_main_traces[*].execution_message"))
          .as("global traces, GREEN clearance")
          .hasSize(greenOutput);
      assertThat(
              JsonPath.<List<String>>read(redDetails, "$.status_main_traces[*].execution_message"))
          .as("global traces, RED clearance")
          .hasSize(1);
      // The complete log and the inject: one trace per asset seen, and the injector's output
      assertThat(JsonPath.<List<String>>read(greenLog, "$.status_main_traces[*].execution_message"))
          .as("complete log, GREEN clearance")
          .hasSize((int) greenAssets + greenOutput);
      assertThat(JsonPath.<List<String>>read(redLog, "$.status_main_traces[*].execution_message"))
          .as("complete log, RED clearance")
          .hasSize(assetsRed.size() + 1);
      assertThat(JsonPath.<String>read(greenInject, "$.inject_status.status_name"))
          .isEqualTo(row.green());
      assertThat(
              JsonPath.<List<String>>read(
                  greenInject, "$.inject_status.status_traces[*].execution_message"))
          .as("inject, GREEN clearance")
          .hasSize((int) greenAssets + greenOutput);
      assertThat(
              JsonPath.<List<String>>read(
                  redInject, "$.inject_status.status_traces[*].execution_message"))
          .as("inject, RED clearance")
          .hasSize(assetsRed.size() + 1);
    }

    @Test
    @DisplayName(
        "given one result per asset, should show the GREEN clearance the status of the GREEN"
            + " asset, as for agents")
    void given_resultPerAsset_should_recomputeFromTheVisibleAssets() throws Exception {
      // Arrange: the GREEN asset succeeded, the RED one failed
      Inject inject = injectorInject(List.of(false, true), List.of(), false);
      String statusId = inject.getStatus().orElseThrow().getId();
      jdbc.update(
          "DELETE FROM execution_traces WHERE execution_inject_status_id = ?"
              + " AND execution_context_identifiers IS NULL",
          statusId);
      jdbc.update(
          "UPDATE injects_statuses SET status_name = 'PARTIAL' WHERE status_id = ?", statusId);
      List<String> assets =
          jdbc.queryForList(
              "SELECT a.asset_id FROM assets a JOIN injects_assets ia ON ia.asset_id = a.asset_id"
                  + " WHERE ia.inject_id = ? ORDER BY cardinality(a.marking_ids), a.asset_id",
              String.class,
              inject.getId());
      for (String asset : assets) {
        jdbc.update(
            "INSERT INTO execution_traces (execution_trace_id, execution_inject_status_id,"
                + " execution_action, execution_status, execution_message, tenant_id,"
                + " execution_context_identifiers) SELECT ?, ?, 'COMPLETE',"
                + " CASE WHEN EXISTS (SELECT 1 FROM assets WHERE asset_id = ? AND ? = ANY(marking_ids))"
                + " THEN 'ERROR' ELSE 'EXECUTED' END, 'scan', tenant_id, ARRAY[?]"
                + " FROM execution_traces WHERE execution_inject_status_id = ? LIMIT 1",
            UUID.randomUUID().toString(),
            statusId,
            asset,
            tlpRed.getId(),
            asset,
            statusId);
      }

      // Act
      grant(tlpGreen);
      String greenDetails = getJson(INJECT_STATUS_URI + "?injectId=" + inject.getId());
      entityManager.clear();
      grant(tlpRed);
      String redDetails = getJson(INJECT_STATUS_URI + "?injectId=" + inject.getId());

      // Assert
      assertThat(JsonPath.<String>read(greenDetails, "$.status_name")).isEqualTo("EXECUTED");
      assertThat(JsonPath.<String>read(redDetails, "$.status_name")).isEqualTo("PARTIAL");
    }
  }

  // -- HELPERS --

  /** An atomic testing on a RED and a GREEN endpoint: the RED agent succeeded, the GREEN failed. */
  private Inject partialInjectOnRedAndGreen() {
    return partialInjectOnRedAndGreen(null);
  }

  /** The same inject, in the given simulation (none: an atomic testing). */
  private Inject partialInjectOnRedAndGreen(ExerciseComposer.Composer simulation) {
    return injectWithRuns(
        InjectStatusFixture.createPartialInjectStatus(),
        List.of(
            new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete()),
            new Run(tlpGreen, ExecutionTraceFixture.createDefaultExecutionTraceError())),
        null,
        simulation);
  }

  /**
   * A PARTIAL status over two agents, with the COMPLETE trace of the GREEN agent only: a recompute
   * reads ERROR whatever the clearance, the stored status reads PARTIAL.
   */
  private Inject partialInjectWithOneTrace(ExerciseComposer.Composer simulation) {
    Inject inject =
        injectWithRuns(
            InjectStatusFixture.createPartialInjectStatus(),
            List.of(new Run(tlpGreen, ExecutionTraceFixture.createDefaultExecutionTraceError())),
            null,
            simulation);
    jdbc.update(
        "UPDATE injects_statuses SET status_expected_agent_count = 2 WHERE status_inject = ?",
        inject.getId());
    return inject;
  }

  private ExerciseComposer.Composer simulation() {
    return exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise());
  }

  private static String simulationInjectsUri(Exercise simulation) {
    return EXERCISE_URI + "/" + simulation.getId() + "/injects";
  }

  private static String resultsByAttackPatternUri(Exercise simulation) {
    return simulationInjectsUri(simulation) + "/results-by-attack-patterns";
  }

  private static List<String> injectIdsIn(String resultsByAttackPattern) {
    return JsonPath.read(resultsByAttackPattern, "$[*].inject_expectation_results[*].inject_id");
  }

  private static String statusInResults(String resultsByAttackPattern, Inject inject) {
    List<String> statuses =
        JsonPath.read(
            resultsByAttackPattern,
            "$[*].inject_expectation_results[?(@.inject_id == '"
                + inject.getId()
                + "')].inject_status_name");
    return statuses.getFirst();
  }

  private static List<Object> scoresInResults(String resultsByAttackPattern, Inject inject) {
    return JsonPath.read(
        resultsByAttackPattern,
        "$[*].inject_expectation_results[?(@.inject_id == '" + inject.getId() + "')].results[*]");
  }

  /** An inject run on a RED agent only, with a successful detection over the whole inject. */
  private Inject scoredInjectOnRedOnly(ExerciseComposer.Composer simulation) {
    Inject inject =
        injectWithRuns(
            InjectStatusFixture.createSuccessStatus(),
            List.of(new Run(tlpRed, ExecutionTraceFixture.createDefaultExecutionTraceComplete())),
            null,
            simulation);
    BaseInjectExpectation detection =
        InjectExpectationFixture.createExpectationWithTypeAndStatus(
            EXPECTATION_TYPE.DETECTION, EXPECTATION_STATUS.SUCCESS);
    detection.setInject(entityManager.getReference(Inject.class, inject.getId()));
    detection.setExercise(entityManager.getReference(Exercise.class, simulation.get().getId()));
    injectExpectationComposer.forExpectation(detection).persist();
    entityManager.flush();
    entityManager.clear();
    return inject;
  }

  /**
   * One agent on an endpoint of the given marking, and the COMPLETE trace it reported (null: none
   * yet).
   */
  private record Run(MarkingDefinition marking, ExecutionTrace complete) {}

  /**
   * An atomic testing dispatched to one agent per run (none: no agent dispatched), with an optional
   * COMPLETE trace of the platform, which carries no agent.
   */
  private Inject injectWithRuns(
      InjectStatus status, List<Run> runs, ExecutionTrace platformComplete) {
    return injectWithRuns(status, runs, platformComplete, null);
  }

  /** The same, in the given simulation (none: an atomic testing). */
  private Inject injectWithRuns(
      InjectStatus status,
      List<Run> runs,
      ExecutionTrace platformComplete,
      ExerciseComposer.Composer simulation) {
    return injectWithTraces(
        status, runs, platformComplete == null ? List.of() : List.of(platformComplete), simulation);
  }

  /**
   * The same, with any number of COMPLETE traces with no agent: the platform's own, or those of the
   * endpoints targeted without an agent.
   */
  private Inject injectWithTraces(
      InjectStatus status,
      List<Run> runs,
      List<ExecutionTrace> completesWithoutAgent,
      ExerciseComposer.Composer simulation) {
    status.setExpectedAgentCount(runs.isEmpty() ? null : runs.size());
    InjectStatusComposer.Composer statusComposer = injectStatusComposer.forInjectStatus(status);
    InjectComposer.Composer injectComposerWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withInjectorContract(
                contract(true)
                    .withAttackPattern(
                        attackPatternComposer.forAttackPattern(
                            AttackPatternFixture.createDefaultAttackPattern())));
    List<Runnable> markings = new ArrayList<>();
    for (Run run : runs) {
      AgentComposer.Composer agent =
          agentComposer.forAgent(AgentFixture.createDefaultAgentService());
      EndpointComposer.Composer endpoint =
          endpointComposer
              .forEndpoint(EndpointFixture.createEndpoint("endpoint-" + uniqueDefinition()))
              .withAgent(agent);
      injectComposerWrapper.withEndpoint(endpoint);
      if (run.complete() != null) {
        statusComposer.withExecutionTrace(completeTrace(run.complete(), agent));
      }
      markings.add(() -> mark(endpoint.get(), run.marking()));
    }
    completesWithoutAgent.forEach(
        trace ->
            statusComposer.withExecutionTrace(executionTraceComposer.forExecutionTrace(trace)));
    injectComposerWrapper.withInjectStatus(statusComposer);
    if (simulation == null) {
      injectComposerWrapper.persist();
    } else {
      simulation.withInject(injectComposerWrapper).persist();
    }
    Inject inject = injectComposerWrapper.get();
    // Flush before the raw-JDBC marking: the rows must exist in the database for the UPDATE
    entityManager.flush();
    markings.forEach(Runnable::run);
    entityManager.clear();
    return inject;
  }

  /**
   * An atomic testing dispatched to an injector over its assets: those sent to it, and those the
   * launcher was refused (RED or GREEN each). Closed, the injector reported one verdict, a success,
   * over all of them; in flight, one global trace of its output so far.
   */
  private Inject injectorInject(List<Boolean> sentRed, List<Boolean> refusedRed, boolean inFlight) {
    InjectStatusComposer.Composer statusComposer =
        injectStatusComposer
            .forInjectStatus(
                inFlight
                    ? InjectStatusFixture.createPendingInjectStatus()
                    : InjectStatusFixture.createSuccessStatus())
            .withExecutionTrace(
                executionTraceComposer.forExecutionTrace(
                    inFlight
                        ? ExecutionTraceFixture.createDefaultExecutionTraceStart()
                        : ExecutionTraceFixture.createDefaultExecutionTraceComplete()));
    InjectComposer.Composer injectComposerWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withInjectorContract(contract(false))
            .withInjectStatus(statusComposer);
    Map<EndpointComposer.Composer, Boolean> sent = endpoints(sentRed, injectComposerWrapper);
    Map<EndpointComposer.Composer, Boolean> refused = endpoints(refusedRed, injectComposerWrapper);
    injectComposerWrapper.persist();
    Inject inject = injectComposerWrapper.get();
    executionExecutorService.saveInjectorTargetsTraces(
        new ResolvedAssetsToExecute(
            sent.keySet().stream()
                .map(endpoint -> new AssetToExecute(endpoint.get()))
                .collect(Collectors.toList()),
            refused.keySet().stream().map(endpoint -> (Asset) endpoint.get()).collect(toSet())),
        inject.getStatus().orElseThrow());
    entityManager.flush();
    Stream.concat(sent.entrySet().stream(), refused.entrySet().stream())
        .forEach(
            endpoint -> mark(endpoint.getKey().get(), endpoint.getValue() ? tlpRed : tlpGreen));
    entityManager.clear();
    return inject;
  }

  /** One endpoint, with no agent, per entry (RED or GREEN), targeted by the inject. */
  private Map<EndpointComposer.Composer, Boolean> endpoints(
      List<Boolean> red, InjectComposer.Composer inject) {
    Map<EndpointComposer.Composer, Boolean> endpoints = new LinkedHashMap<>();
    for (Boolean isRed : red) {
      EndpointComposer.Composer endpoint =
          endpointComposer.forEndpoint(
              EndpointFixture.createEndpoint("endpoint-" + uniqueDefinition()));
      inject.withEndpoint(endpoint);
      endpoints.put(endpoint, isRed);
    }
    return endpoints;
  }

  /** A contract dispatched to agents, or to its injector. */
  private InjectorContractComposer.Composer contract(boolean throughAgents) {
    InjectorContract contract = InjectorContractFixture.createDefaultInjectorContract();
    contract.setNeedsExecutor(throughAgents);
    return injectorContractComposer
        .forInjectorContract(contract)
        .withInjector(InjectorFixture.createDefaultPayloadInjector());
  }

  private ExecutionTraceComposer.Composer completeTrace(
      ExecutionTrace trace, AgentComposer.Composer agent) {
    return executionTraceComposer.forExecutionTrace(trace).withAgent(agent);
  }

  private String search() throws Exception {
    return mvc.perform(
            post(ATOMIC_TESTING_SEARCH_URI)
                .content(asJsonString(PaginationFixture.getDefault().size(100).build()))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String searchUnchecked() {
    try {
      return search();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private String getJson(String uri) throws Exception {
    return mvc.perform(get(uri).accept(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private static String statusInPage(String page, Inject inject) {
    List<String> statuses =
        JsonPath.read(
            page,
            "$.content[?(@.inject_id == '" + inject.getId() + "')].inject_status.status_name");
    assertThat(statuses).hasSize(1);
    return statuses.getFirst();
  }

  private static String statusInList(String injects, Inject inject) {
    List<String> statuses =
        JsonPath.read(
            injects, "$[?(@.inject_id == '" + inject.getId() + "')].inject_status.status_name");
    assertThat(statuses).hasSize(1);
    return statuses.getFirst();
  }

  /** Grants markings to the group the user belongs to, and drops the cached clearance. */
  private void grant(MarkingDefinition marking) {
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        group.getId(),
        marking.getId());
    clearanceCache.evictForUser(userId);
  }

  /** Out-of-band write of the stored status, read again by the next request. */
  private void storeStatus(List<Inject> injects, String status) {
    injects.forEach(
        inject ->
            jdbc.update(
                "UPDATE injects_statuses SET status_name = ? WHERE status_inject = ?",
                status,
                inject.getId()));
    entityManager.clear();
  }

  private void mark(Endpoint endpoint, MarkingDefinition marking) {
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {marking.getId()},
        endpoint.getId());
  }

  private MarkingDefinition marking(int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }
}

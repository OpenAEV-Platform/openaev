package io.openaev.rest.dashboard;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.engine.EngineContext;
import io.openaev.engine.EsModel;
import io.openaev.engine.facade.EngineService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.FindingFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the dashboard search returns the scenarios and simulations the scenario and simulation
 * listings show to the same caller, and the injects, expectations and findings tied to them. In
 * each tenant of the request scope, a caller holding the assessment access right (or the full
 * access capability) reads every one of that tenant; any other caller reads the scenarios and
 * simulations it holds a grant on. A simulation is read through a grant on that simulation, not
 * through a grant on the scenario it is made from.
 */
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("dashboard search follows the grants of the caller")
class DashboardSearchGrantScopeApiTest extends IntegrationTest {

  private static final String SEARCH_URI = TENANT_PREFIX + "/dashboards/search/{search}";
  private static final String UNPREFIXED_SEARCH_URI = "/api/dashboards/search/{search}";
  private static final String TENANT_HEADER = "X-Tenant-Ids";
  // A word no other fixture uses: the search matches by prefix on each term.
  private static final String TERM = "Quillwortdashscope";
  private static final String IDS = "$[*].base_id";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EngineService engineService;
  @Autowired private EngineContext engineContext;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private FindingComposer findingComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;
  @Autowired private JdbcTemplate jdbc;

  /** The documents seeded in one tenant, by what the caller holds on them. */
  private record Seed(
      String grantedScenario,
      String ungrantedScenario,
      String ungrantedSimulation,
      String simulationOfGrantedScenario,
      String grantedSimulation,
      String injectOfUngrantedSimulation,
      String findingOfUngrantedSimulation,
      String injectOfGrantedSimulation,
      String findingOfGrantedSimulation,
      String injectOfSimulationOfGrantedScenario,
      String findingOfSimulationOfGrantedScenario,
      String injectOfGrantedScenario,
      String injectOfUngrantedScenario,
      String injectWithoutParent,
      String vulnerableEndpointOfUngrantedSimulation,
      String vulnerableEndpointOfGrantedSimulation,
      String endpoint) {
    /** Every document id of the seed that the search indexes. */
    List<String> indexedIds() {
      return Stream.of(
              grantedScenario,
              ungrantedScenario,
              ungrantedSimulation,
              simulationOfGrantedScenario,
              grantedSimulation,
              injectOfUngrantedSimulation,
              findingOfUngrantedSimulation,
              injectOfGrantedSimulation,
              findingOfGrantedSimulation,
              injectOfSimulationOfGrantedScenario,
              findingOfSimulationOfGrantedScenario,
              injectOfGrantedScenario,
              injectOfUngrantedScenario,
              injectWithoutParent,
              vulnerableEndpointOfUngrantedSimulation,
              vulnerableEndpointOfGrantedSimulation,
              endpoint)
          .toList();
    }
  }

  @BeforeEach
  void resetIndex() throws Exception {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    findingComposer.reset();
    endpointComposer.reset();
    for (EsModel<?> model : engineContext.getModels()) {
      engineService.cleanUpIndex(model.getName());
    }
  }

  // -- Rule tests: what the caller holds no grant on is absent --

  @Test
  @DisplayName("given no grant on them, should not return the scenario nor the simulation")
  void given_noGrantOnThem_should_notReturnTheScenarioNorTheSimulation() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = search(tenant);

    assertRowExists("scenarios", "scenario_id", seed.ungrantedScenario());
    assertRowExists("exercises", "exercise_id", seed.ungrantedSimulation());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.grantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seed.grantedSimulation())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedSimulation()))));
  }

  @Test
  @DisplayName(
      "given no grant on them, should not return the injects nor the findings of the simulation")
  void given_noGrantOnThem_should_notReturnTheInjectsNorTheFindingsOfTheSimulation()
      throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = search(tenant);

    assertRowExists("injects", "inject_id", seed.injectOfUngrantedSimulation());
    assertRowExists("findings", "finding_id", seed.findingOfUngrantedSimulation());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfGrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seed.findingOfGrantedSimulation())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfUngrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.findingOfUngrantedSimulation()))));
  }

  @Test
  @DisplayName("given a grant on the scenario only, should not return a simulation made from it")
  void given_grantOnTheScenarioOnly_should_notReturnTheSimulationMadeFromIt() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = search(tenant);

    assertRowExists("exercises", "exercise_id", seed.simulationOfGrantedScenario());
    assertRowExists("injects", "inject_id", seed.injectOfSimulationOfGrantedScenario());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.grantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfGrantedScenario())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.simulationOfGrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfSimulationOfGrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.findingOfSimulationOfGrantedScenario()))));
  }

  @Test
  @DisplayName("given no grant on the scenario, should not return its inject")
  void given_noGrantOnTheScenario_should_notReturnItsInject() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = search(tenant);

    assertRowExists("injects", "inject_id", seed.injectOfUngrantedScenario());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfGrantedScenario())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfUngrantedScenario()))));
  }

  @Test
  @DisplayName("given no grant on the simulation, should not return its vulnerable endpoint")
  void given_noGrantOnTheSimulation_should_notReturnItsVulnerableEndpoint() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = search(tenant);

    assertRowExists("exercises", "exercise_id", seed.ungrantedSimulation());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.vulnerableEndpointOfGrantedSimulation())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.vulnerableEndpointOfUngrantedSimulation()))));
  }

  @Test
  @DisplayName("given a caller with no grant at all, should return only what no grant scopes")
  void given_callerWithNoGrantAtAll_should_returnOnlyWhatNoGrantScopes() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedIn(tenant, false);
    index(seed);

    ResultActions result = search(tenant);

    assertRowExists("scenarios", "scenario_id", seed.grantedScenario());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.endpoint())))
        .andExpect(jsonPath(IDS, hasItem(seed.injectWithoutParent())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.grantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.grantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfGrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.findingOfGrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfGrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.vulnerableEndpointOfGrantedSimulation()))));
  }

  @Test
  @DisplayName("given no grant on them, on the route without tenant prefix, should not return them")
  void given_noGrantOnThem_onTheRouteWithoutTenantPrefix_should_notReturnThem() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    ResultActions result = searchUnprefixed(tenant);

    assertRowExists("scenarios", "scenario_id", seed.ungrantedScenario());
    result
        .andExpect(jsonPath(IDS, hasItem(seed.grantedScenario())))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.ungrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.injectOfUngrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seed.findingOfUngrantedSimulation()))));
  }

  // -- Rule tests: what the caller reads in the listings is present --

  @Test
  @DisplayName("given a grant on a simulation made from another scenario, should return it")
  void given_grantOnSimulationMadeFromAnotherScenario_should_returnIt() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    search(tenant).andExpect(jsonPath(IDS, hasItem(seed.grantedSimulation())));
  }

  @Test
  @DisplayName("given a grant on a simulation, should return its injects and its findings")
  void given_grantOnSimulation_should_returnItsInjectsAndItsFindings() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    search(tenant)
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfGrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seed.findingOfGrantedSimulation())));
  }

  @Test
  @DisplayName("given a grant on the scenario, should return its inject")
  void given_grantOnTheScenario_should_returnItsInject() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    search(tenant).andExpect(jsonPath(IDS, hasItem(seed.injectOfGrantedScenario())));
  }

  @Test
  @DisplayName("given an inject of no scenario and no simulation, should return it")
  void given_injectOfNoScenarioAndNoSimulation_should_returnIt() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    search(tenant).andExpect(jsonPath(IDS, hasItem(seed.injectWithoutParent())));
  }

  @Test
  @DisplayName("given the assessment access right in the tenant, should return every document")
  void given_assessmentAccessRight_should_returnEveryDocument() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
    Seed seed = seedAndIndex(tenant);

    assertReturnsEveryDocument(search(tenant), seed);
  }

  @Test
  @DisplayName("given the full access capability in the tenant, should return every document")
  void given_fullAccessCapability_should_returnEveryDocument() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.BYPASS));
    Seed seed = seedAndIndex(tenant);

    assertReturnsEveryDocument(search(tenant), seed);
  }

  @Test
  @WithMockUser(isAdmin = true)
  @DisplayName("given an administrator, should return every document")
  void given_administrator_should_returnEveryDocument() throws Exception {
    String tenant = tenantHelper.createTenantWithCurrentUser("dashboard-scope-admin").getId();
    Seed seed = seedAndIndex(tenant);

    assertReturnsEveryDocument(search(tenant), seed);
  }

  @Test
  @DisplayName("given a caller with grants only, should return the other kinds of document")
  void given_grantsOnly_should_returnOtherKindsOfDocument() throws Exception {
    String tenant = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seed = seedAndIndex(tenant);

    search(tenant)
        .andExpect(jsonPath(IDS, hasItem(seed.endpoint())))
        .andExpect(jsonPath(IDS, hasItem(seed.grantedScenario())));
  }

  @Test
  @DisplayName("given the access right in tenant A only, should decide in each tenant of the scope")
  void given_accessRightInOneTenantOnly_should_decideInEachTenant() throws Exception {
    String tenantA = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
    String tenantB = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seedA = seedIn(tenantA, true);
    Seed seedB = seedIn(tenantB, true);
    index(seedA, seedB);

    ResultActions result = searchUnprefixed(tenantA + "," + tenantB);

    // Tenant A: every document. Tenant B: the granted ones only.
    result
        .andExpect(jsonPath(IDS, hasItem(seedA.ungrantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seedA.ungrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seedA.findingOfUngrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seedB.grantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seedB.grantedSimulation())))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.ungrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.ungrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.findingOfUngrantedSimulation()))));
  }

  @Test
  @DisplayName("given grants held only through a group of A, should not return the documents of B")
  void given_grantsHeldOnlyThroughGroupOfA_should_notReturnTheDocumentsOfB() throws Exception {
    String tenantA = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    String tenantB = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seedB = seedIn(tenantB, tenantA);
    index(seedB);

    ResultActions result = searchUnprefixed(tenantA + "," + tenantB);

    assertRowExists("scenarios", "scenario_id", seedB.grantedScenario());
    assertRowExists("exercises", "exercise_id", seedB.grantedSimulation());
    result
        .andExpect(jsonPath(IDS, not(hasItem(seedB.grantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.grantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.injectOfGrantedScenario()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.injectOfGrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.findingOfGrantedSimulation()))))
        .andExpect(jsonPath(IDS, not(hasItem(seedB.vulnerableEndpointOfGrantedSimulation()))));
  }

  @Test
  @DisplayName("given grants held through a group of B, should return the documents of B")
  void given_grantsHeldThroughGroupOfB_should_returnTheDocumentsOfB() throws Exception {
    String tenantA = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    String tenantB = tenantWith(Set.of(Capability.ACCESS_DASHBOARDS));
    Seed seedB = seedIn(tenantB, tenantB);
    index(seedB);

    ResultActions result = searchUnprefixed(tenantA + "," + tenantB);

    result
        .andExpect(jsonPath(IDS, hasItem(seedB.grantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seedB.grantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seedB.injectOfGrantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seedB.injectOfGrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seedB.findingOfGrantedSimulation())));
  }

  // -- Helpers --

  private void assertReturnsEveryDocument(ResultActions result, Seed seed) throws Exception {
    result
        .andExpect(jsonPath(IDS, hasItem(seed.ungrantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seed.ungrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seed.simulationOfGrantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfUngrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seed.findingOfUngrantedSimulation())))
        .andExpect(jsonPath(IDS, hasItem(seed.injectOfUngrantedScenario())))
        .andExpect(jsonPath(IDS, hasItem(seed.vulnerableEndpointOfUngrantedSimulation())));
  }

  private void assertRowExists(String table, String column, String id) {
    Integer count =
        jdbc.queryForObject(
            "SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, id);
    assertThat(count).isEqualTo(1);
  }

  private String tenantWith(Set<Capability> capabilities) throws Exception {
    return tenantHelper
        .createTenantWithCapabilities("dashboard-scope-" + UUID.randomUUID(), capabilities)
        .getId();
  }

  private ResultActions search(String tenantId) throws Exception {
    return mvc.perform(get(SEARCH_URI, tenantId, TERM)).andExpect(status().isOk());
  }

  private ResultActions searchUnprefixed(String tenantIds) throws Exception {
    return mvc.perform(get(UNPREFIXED_SEARCH_URI, TERM).header(TENANT_HEADER, tenantIds))
        .andExpect(status().isOk());
  }

  private Seed seedAndIndex(String tenantId) throws Exception {
    Seed seed = seedIn(tenantId, true);
    index(seed);
    return seed;
  }

  /** Indexes everything, then waits until every document of the seeds is searchable by its id. */
  private void index(Seed... seeds) throws Exception {
    entityManager.flush();
    entityManager.clear();
    engineService.bulkProcessing(engineContext.getModels().stream());
    List<String> expected = Stream.of(seeds).flatMap(seed -> seed.indexedIds().stream()).toList();
    // The engine indexes asynchronously
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () ->
                assertThat(expected)
                    .allSatisfy(
                        id ->
                            assertThat(engineService.searchUnscoped(TxCtx.allTenants(), id, null))
                                .as("document %s is searchable", id)
                                .isNotEmpty()));
  }

  /**
   * Seeds the tenant, and gives the caller (through a group of that tenant) a grant on one scenario
   * and on one simulation made from another scenario.
   */
  private Seed seedIn(String tenantId, boolean withGrants) {
    return seedIn(tenantId, withGrants ? tenantId : null);
  }

  /** As {@link #seedIn(String, boolean)}, the grants held through a group of {@code holderId}. */
  private Seed seedIn(String tenantId, String holderId) {
    Tenant tenant = new Tenant(tenantId);
    ScenarioDocuments grantedScenarioDocs = persistScenario(tenant, "granted scenario");
    ScenarioDocuments ungrantedScenarioDocs = persistScenario(tenant, "ungranted scenario");
    Scenario grantedScenario = grantedScenarioDocs.scenario();
    Scenario ungrantedScenario = ungrantedScenarioDocs.scenario();

    Documents ungranted = persistSimulation(tenant, "ungranted simulation", ungrantedScenario);
    Documents fromGranted = persistSimulation(tenant, "made from granted", grantedScenario);
    Documents granted = persistSimulation(tenant, "granted simulation", ungrantedScenario);

    Inject orphan = InjectFixture.getDefaultInject();
    orphan.setTitle(TERM + " inject without parent");
    String orphanId = injectComposer.forInject(orphan).withTenant(tenant).persist().get().getId();

    Endpoint endpoint = EndpointFixture.createEndpoint(TERM + " endpoint");
    endpoint.setTenant(tenant);
    String endpointId = endpointComposer.forEndpoint(endpoint).persist().get().getId();

    if (holderId != null) {
      grantThroughGroupOf(
          holderId,
          List.of(
              new GrantSpec(grantedScenario.getId(), Grant.GRANT_RESOURCE_TYPE.SCENARIO),
              new GrantSpec(granted.simulation().getId(), Grant.GRANT_RESOURCE_TYPE.SIMULATION)));
    }

    return new Seed(
        grantedScenario.getId(),
        ungrantedScenario.getId(),
        ungranted.simulation().getId(),
        fromGranted.simulation().getId(),
        granted.simulation().getId(),
        ungranted.inject().getId(),
        ungranted.finding().getId(),
        granted.inject().getId(),
        granted.finding().getId(),
        fromGranted.inject().getId(),
        fromGranted.finding().getId(),
        grantedScenarioDocs.inject().getId(),
        ungrantedScenarioDocs.inject().getId(),
        orphanId,
        ungranted.vulnerableEndpoint(),
        granted.vulnerableEndpoint(),
        endpointId);
  }

  private record GrantSpec(String resourceId, Grant.GRANT_RESOURCE_TYPE resourceType) {}

  private record ScenarioDocuments(Scenario scenario, Inject inject) {}

  private record Documents(
      Exercise simulation, Inject inject, Finding finding, String vulnerableEndpoint) {}

  private ScenarioDocuments persistScenario(Tenant tenant, String label) {
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setName(TERM + " " + label);
    scenario.setTenant(tenant);
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTitle(TERM + " inject of " + label);
    scenarioComposer.forScenario(scenario).withInject(injectComposer.forInject(inject)).persist();
    return new ScenarioDocuments(scenario, inject);
  }

  private Documents persistSimulation(Tenant tenant, String label, Scenario madeFrom) {
    Finding finding = FindingFixture.createDefaultTextFinding();
    finding.setValue(TERM + " finding " + label);
    FindingComposer.Composer findingWrapper = findingComposer.forFinding(finding);
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTitle(TERM + " inject " + label);
    Endpoint host = EndpointFixture.createEndpoint(TERM + " host " + label);
    host.setHostname(TERM + "-host-" + label.replace(" ", "-"));
    host.setTenant(tenant);
    EndpointComposer.Composer hostWrapper = endpointComposer.forEndpoint(host).persist();
    FindingComposer.Composer cveWrapper =
        findingComposer
            .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
            .withEndpoint(hostWrapper);
    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(inject)
            .withEndpoint(hostWrapper)
            .withFinding(findingWrapper)
            .withFinding(cveWrapper);
    Exercise exercise = ExerciseFixture.createDefaultIncidentResponseExercise();
    exercise.setName(TERM + " " + label);
    exercise.setScenario(madeFrom);
    exerciseComposer.forExercise(exercise).withTenant(tenant).withInject(injectWrapper).persist();
    // A vulnerable endpoint document is named after its endpoint and its simulation.
    return new Documents(
        exercise, inject, finding, hostWrapper.get().getId() + "_" + exercise.getId());
  }

  /** A group of the tenant, whose only member is the caller, holding the grants given. */
  private void grantThroughGroupOf(String tenantId, List<GrantSpec> grants) {
    Group group = TenantGroupFixture.getGroup("dashboard-scope-" + UUID.randomUUID());
    group.setTenant(new Tenant(tenantId));
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    for (GrantSpec spec : grants) {
      Grant grant =
          grantRepository.save(
              Grant.of(Grant.GRANT_TYPE.OBSERVER, saved, spec.resourceId(), spec.resourceType()));
      saved.getGrants().add(grant);
    }
    groupRepository.save(saved);
    entityManager.flush();
  }
}

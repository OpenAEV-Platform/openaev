package io.openaev.rest.dashboard;

import static io.openaev.api.attack_pattern.AttackPatternCoverageApi.ATTACK_PATTERN_URI;
import static io.openaev.api.attack_pattern.AttackPatternCoverageApi.COVERAGE_URI;
import static io.openaev.api.attack_pattern.AttackPatternCoverageApi.TENANT_URI;
import static io.openaev.rest.dashboard.DashboardApi.AD_HOC_URI;
import static io.openaev.rest.dashboard.DashboardApi.DASHBOARD_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.TENANT_DASHBOARD_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ExerciseStatus;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.engine.EngineContext;
import io.openaev.engine.EsModel;
import io.openaev.engine.api.ListConfiguration;
import io.openaev.engine.facade.EngineService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.FindingFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.awaitility.Awaitility;
import org.springframework.data.repository.CrudRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Seeds the documents of the dashboard search tests in a tenant, indexes them, runs the search on
 * both route forms, and reads the seeded rows back in the scope of the tenant that owns them.
 */
@Component
@RequiredArgsConstructor
public class DashboardSearchTestHelper {

  /** A word no other fixture uses: the search matches by prefix on each term. */
  public static final String TERM = "Quillwortdashscope";

  /** The ids of the documents of a search response. */
  public static final String IDS = "$[*].base_id";

  private static final String SEARCH_URI = TENANT_DASHBOARD_URI + "/search/{search}";
  private static final String UNPREFIXED_SEARCH_URI = DASHBOARD_URI + "/search/{search}";
  static final String TENANT_HEADER = "X-Tenant-Ids";

  private final TenantIsolationTestHelper tenantHelper;
  private final TestUserHolder testUserHolder;
  private final EntityManager entityManager;
  private final TenantScopedTransaction tenantTx;
  private final EngineService engineService;
  private final EngineContext engineContext;
  private final ScenarioComposer scenarioComposer;
  private final ExerciseComposer exerciseComposer;
  private final InjectComposer injectComposer;
  private final FindingComposer findingComposer;
  private final EndpointComposer endpointComposer;
  private final GroupRepository groupRepository;
  private final GrantRepository grantRepository;
  private final ExerciseRepository exerciseRepository;
  private final AttackPatternComposer attackPatternComposer;
  private final InjectorContractComposer injectorContractComposer;
  private final InjectExpectationComposer injectExpectationComposer;
  private final InjectorFixture injectorFixture;
  private final ObjectMapper mapper;

  /** The documents seeded in one tenant, by what the caller holds on them. */
  public record Seed(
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

  /** One attack pattern, with a met prevention expectation in each of two simulations. */
  public record Coverage(
      String attackPattern, String expectationOfGrantedSimulation, String expectationOfOther) {}

  /**
   * Two atomic testings of one tenant, each with a met prevention expectation that the coverage
   * matrix counts; the caller holds a grant on the first one only.
   */
  public record AtomicTestings(
      String attackPattern,
      String grantedInject,
      String otherInject,
      String expectationOfGranted,
      String expectationOfOther) {}

  private record GrantSpec(String resourceId, Grant.GRANT_RESOURCE_TYPE resourceType) {}

  private record ScenarioDocuments(Scenario scenario, Inject inject) {}

  private record Documents(
      Exercise simulation, Inject inject, Finding finding, String vulnerableEndpoint) {}

  /** Resets the composers and empties every index of the engine. */
  public void reset() throws Exception {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    findingComposer.reset();
    endpointComposer.reset();
    attackPatternComposer.reset();
    injectorContractComposer.reset();
    injectExpectationComposer.reset();
    for (EsModel<?> model : engineContext.getModels()) {
      engineService.cleanUpIndex(model.getName());
    }
  }

  /** A new tenant whose member is the caller, holding {@code capabilities} there. */
  public String tenantWith(Set<Capability> capabilities) throws Exception {
    return tenantHelper
        .createTenantWithCapabilities("dashboard-scope-" + UUID.randomUUID(), capabilities)
        .getId();
  }

  /** A new tenant whose member is the caller, with no role of its own there. */
  public String tenantWithCaller() throws Exception {
    return tenantHelper.createTenantWithCurrentUser("dashboard-scope-admin").getId();
  }

  /** Seeds the tenant with the grants of the caller held there, then indexes it. */
  public Seed seedAndIndex(String tenantId) throws Exception {
    Seed seed = seedIn(tenantId, true);
    index(seed);
    return seed;
  }

  /**
   * The body of an ad-hoc list widget, once its status is OK: on the route of the tenant {@code
   * tenants} when {@code prefixed}, else on the route without prefix scoped by the header.
   */
  public String adHocList(MockMvc mvc, String tenants, boolean prefixed, ListConfiguration config)
      throws Exception {
    MockHttpServletRequestBuilder request =
        prefixed
            ? post(TENANT_DASHBOARD_URI + AD_HOC_URI + ENTITIES_URI, tenants)
            : post(DASHBOARD_URI + AD_HOC_URI + ENTITIES_URI).header(TENANT_HEADER, tenants);
    return bodyOf(
        mvc,
        request
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(Map.of("widget_config", config)))
            .with(csrf()));
  }

  /** The body of the coverage matrix, once its status is OK, as {@link #adHocList} reads. */
  public String coverage(MockMvc mvc, String tenants, boolean prefixed) throws Exception {
    return bodyOf(mvc, coverageRequest(tenants, prefixed));
  }

  /** The body of the coverage matrix of the {@code latest} last finished simulations. */
  public String coverage(MockMvc mvc, String tenants, boolean prefixed, int latest)
      throws Exception {
    return bodyOf(mvc, coverageRequest(tenants, prefixed).param("latest", String.valueOf(latest)));
  }

  private static MockHttpServletRequestBuilder coverageRequest(String tenants, boolean prefixed) {
    return prefixed
        ? get(TENANT_URI + COVERAGE_URI, tenants)
        : get(ATTACK_PATTERN_URI + COVERAGE_URI).header(TENANT_HEADER, tenants);
  }

  /**
   * Marks the simulation of the tenant finished, ended at {@code end}, then clears the persistence
   * context: the next request loads the caller in its own scope, as {@link #indexAndWaitFor} does.
   */
  public void finish(String tenantId, String simulationId, Instant end) {
    tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantId),
        () -> {
          Exercise simulation = exerciseRepository.findById(simulationId).orElseThrow();
          simulation.setStatus(ExerciseStatus.FINISHED);
          simulation.setEnd(end);
          return exerciseRepository.save(simulation);
        });
    entityManager.flush();
    entityManager.clear();
  }

  /** The body of the search on the route of the tenant, once its status is OK. */
  public String search(MockMvc mvc, String tenantId) throws Exception {
    return bodyOf(mvc, get(SEARCH_URI, tenantId, TERM));
  }

  /** The body of the search on the route without tenant prefix, scoped by the tenant header. */
  public String searchUnprefixed(MockMvc mvc, String tenantIds) throws Exception {
    return bodyOf(mvc, get(UNPREFIXED_SEARCH_URI, TERM).header(TENANT_HEADER, tenantIds));
  }

  private static String bodyOf(MockMvc mvc, RequestBuilder request) throws Exception {
    return mvc.perform(request)
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /** Asserts that {@code repository} finds the row {@code id}, read in the scope of its tenant. */
  public void assertRowExists(
      String ownerTenantId, CrudRepository<?, String> repository, String id) {
    entityManager.flush();
    entityManager.clear();
    boolean found =
        tenantTx.executeOnCurrentTransaction(
            TxCtx.forTenant(ownerTenantId), () -> repository.existsById(id));
    assertThat(found).as("row %s exists in its tenant", id).isTrue();
  }

  /** Indexes everything, then waits until every document of the seeds is searchable by its id. */
  public void index(Seed... seeds) throws Exception {
    indexAndWaitFor(Stream.of(seeds).flatMap(seed -> seed.indexedIds().stream()).toList());
  }

  /**
   * Gives the granted and the ungranted simulation of the seed an inject whose contract carries one
   * attack pattern, with a met prevention expectation, then indexes them with the seed.
   */
  public Coverage seedCoverageAndIndex(String tenantId, Seed seed) throws Exception {
    AttackPatternComposer.Composer pattern = attackPattern(tenantId, "T9301.001");
    InjectorContractComposer.Composer contract = contractWith(tenantId, pattern);
    String ofGranted = metPreventionIn(tenantId, seed.grantedSimulation(), contract);
    String ofOther = metPreventionIn(tenantId, seed.ungrantedSimulation(), contract);
    List<String> expected = new ArrayList<>(seed.indexedIds());
    expected.addAll(List.of(ofGranted, ofOther));
    indexAndWaitFor(expected);
    return new Coverage(pattern.get().getId(), ofGranted, ofOther);
  }

  /**
   * Seeds two atomic testings in the tenant, gives the caller (through a group of that tenant) a
   * grant on the first one, then indexes them.
   */
  public AtomicTestings seedAtomicTestingsAndIndex(String tenantId) throws Exception {
    AttackPatternComposer.Composer pattern = attackPattern(tenantId, "T9302.001");
    InjectorContractComposer.Composer contract = contractWith(tenantId, pattern);
    Inject granted = atomicTesting(tenantId, "granted atomic testing", contract);
    Inject other = atomicTesting(tenantId, "ungranted atomic testing", contract);
    grantThroughGroupOf(
        tenantId,
        List.of(new GrantSpec(granted.getId(), Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING)));
    AtomicTestings seeded =
        new AtomicTestings(
            pattern.get().getId(),
            granted.getId(),
            other.getId(),
            granted.getExpectations().getFirst().getId(),
            other.getExpectations().getFirst().getId());
    indexAndWaitFor(
        List.of(
            seeded.grantedInject(),
            seeded.otherInject(),
            seeded.expectationOfGranted(),
            seeded.expectationOfOther()));
    return seeded;
  }

  private AttackPatternComposer.Composer attackPattern(String tenantId, String externalId) {
    return attackPatternComposer.forAttackPattern(
        AttackPatternFixture.createAttackPatternsWithExternalId(externalId, tenantId));
  }

  private InjectorContractComposer.Composer contractWith(
      String tenantId, AttackPatternComposer.Composer pattern) {
    return injectorContractComposer
        .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
        .withTenant(new Tenant(tenantId))
        .withInjector(injectorFixture.getWellKnownOaevImplantInjector(tenantId))
        .withAttackPattern(pattern);
  }

  /** An inject of no scenario and no simulation, with a met prevention expectation. */
  private Inject atomicTesting(
      String tenantId, String label, InjectorContractComposer.Composer contract) {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTitle(TERM + " " + label);
    return injectComposer
        .forInject(inject)
        .withTenant(new Tenant(tenantId))
        .withInjectorContract(contract)
        .withExpectation(injectExpectationComposer.forExpectation(metPrevention()))
        .persist()
        .get();
  }

  private static BaseInjectExpectation metPrevention() {
    return InjectExpectationFixture.createExpectationWithTypeAndStatus(
        BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
        BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
  }

  private String metPreventionIn(
      String tenantId, String simulationId, InjectorContractComposer.Composer contract) {
    Exercise simulation =
        tenantTx.executeOnCurrentTransaction(
            TxCtx.forTenant(tenantId),
            () -> exerciseRepository.findById(simulationId).orElseThrow());
    BaseInjectExpectation expectation = metPrevention();
    expectation.setExercise(simulation);
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTitle(TERM + " inject with an expectation");
    inject.setExercise(simulation);
    injectComposer
        .forInject(inject)
        .withInjectorContract(contract)
        .withExpectation(injectExpectationComposer.forExpectation(expectation))
        .persist();
    return expectation.getId();
  }

  private void indexAndWaitFor(List<String> expected) throws Exception {
    entityManager.flush();
    entityManager.clear();
    engineService.bulkProcessing(engineContext.getModels().stream());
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
  public Seed seedIn(String tenantId, boolean withGrants) {
    return seedIn(tenantId, withGrants ? tenantId : null);
  }

  /** As {@link #seedIn(String, boolean)}, the grants held through a group of {@code holderId}. */
  public Seed seedIn(String tenantId, String holderId) {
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

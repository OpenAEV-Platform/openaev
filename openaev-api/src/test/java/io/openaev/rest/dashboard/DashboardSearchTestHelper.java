package io.openaev.rest.dashboard;

import static io.openaev.rest.dashboard.DashboardApi.DASHBOARD_URI;
import static io.openaev.rest.dashboard.DashboardApi.TENANT_DASHBOARD_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.context.TenantScopedTransaction;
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
import io.openaev.engine.security.EngineReadScope;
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
import io.openaev.utils.mockUser.TestUserHolder;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.awaitility.Awaitility;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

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
  private static final String TENANT_HEADER = "X-Tenant-Ids";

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
                            assertThat(
                                    engineService.search(
                                        TxCtx.allTenants(),
                                        EngineReadScope.unrestricted(null),
                                        id,
                                        null))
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

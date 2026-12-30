package io.openaev.rest.dashboard;

import static io.openaev.rest.dashboard.DashboardSearchTestHelper.IDS;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.Seed;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the dashboard search returns the scenarios and simulations the scenario and simulation
 * listings show to the same caller, and the injects, expectations and findings tied to them. A
 * caller without the assessment access right in a tenant reads, in that tenant, only the scenarios
 * and simulations it holds a grant on through a group of that tenant, and the documents tied to
 * them. A simulation is read through a grant on that simulation, not through a grant on the
 * scenario it is made from. {@link DashboardSearchListingParityApiTest} covers what such a caller
 * reads.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("dashboard search leaves out what the caller holds no grant on")
class DashboardSearchGrantScopeApiTest extends IntegrationTest {

  private static final Set<Capability> DASHBOARDS_ONLY = Set.of(Capability.ACCESS_DASHBOARDS);

  @Autowired private MockMvc mvc;
  @Autowired private DashboardSearchTestHelper helper;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private FindingRepository findingRepository;
  @MockitoBean private PreviewFeatureService previewFeatureService;

  @BeforeEach
  void resetIndex() throws Exception {
    // The test properties without MARKING: with it on, the search also applies the capability per
    // type of the reader scope
    when(previewFeatureService.isFeatureEnabled(any())).thenReturn(false);
    helper.reset();
  }

  @Nested
  @DisplayName("in the tenant of the request")
  class InOneTenant {

    @Test
    @DisplayName("given no grant on them, should not return the scenario nor the simulation")
    void given_noGrantOnThem_should_notReturnTheScenarioNorTheSimulation() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      helper.assertRowExists(tenant, exerciseRepository, seed.ungrantedSimulation());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.grantedScenario(), seed.grantedSimulation())
          .doesNotContain(seed.ungrantedScenario(), seed.ungrantedSimulation());
    }

    @Test
    @DisplayName(
        "given no grant on them, should not return the injects nor the findings of the simulation")
    void given_noGrantOnThem_should_notReturnTheInjectsNorTheFindingsOfTheSimulation()
        throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, injectRepository, seed.injectOfUngrantedSimulation());
      helper.assertRowExists(tenant, findingRepository, seed.findingOfUngrantedSimulation());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.injectOfGrantedSimulation(), seed.findingOfGrantedSimulation())
          .doesNotContain(seed.injectOfUngrantedSimulation(), seed.findingOfUngrantedSimulation());
    }

    @Test
    @DisplayName("given a grant on the scenario only, should not return a simulation made from it")
    void given_grantOnTheScenarioOnly_should_notReturnTheSimulationMadeFromIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, exerciseRepository, seed.simulationOfGrantedScenario());
      helper.assertRowExists(tenant, injectRepository, seed.injectOfSimulationOfGrantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.grantedScenario(), seed.injectOfGrantedScenario())
          .doesNotContain(
              seed.simulationOfGrantedScenario(),
              seed.injectOfSimulationOfGrantedScenario(),
              seed.findingOfSimulationOfGrantedScenario());
    }

    @Test
    @DisplayName("given no grant on the scenario, should not return its inject")
    void given_noGrantOnTheScenario_should_notReturnItsInject() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, injectRepository, seed.injectOfUngrantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.injectOfGrantedScenario())
          .doesNotContain(seed.injectOfUngrantedScenario());
    }

    @Test
    @DisplayName("given no grant on the simulation, should not return its vulnerable endpoint")
    void given_noGrantOnTheSimulation_should_notReturnItsVulnerableEndpoint() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, exerciseRepository, seed.ungrantedSimulation());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.vulnerableEndpointOfGrantedSimulation())
          .doesNotContain(seed.vulnerableEndpointOfUngrantedSimulation());
    }

    @Test
    @DisplayName("given a caller with no grant at all, should return only what no grant scopes")
    void given_callerWithNoGrantAtAll_should_returnOnlyWhatNoGrantScopes() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedIn(tenant, false);
      helper.index(seed);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.grantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.endpoint(), seed.injectWithoutParent())
          .doesNotContain(
              seed.grantedScenario(),
              seed.ungrantedScenario(),
              seed.grantedSimulation(),
              seed.ungrantedSimulation(),
              seed.injectOfGrantedSimulation(),
              seed.findingOfGrantedSimulation(),
              seed.injectOfGrantedScenario(),
              seed.vulnerableEndpointOfGrantedSimulation());
    }

    @Test
    @DisplayName(
        "given no grant on them, on the route without tenant prefix, should not return them")
    void given_noGrantOnThem_onTheRouteWithoutTenantPrefix_should_notReturnThem() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.searchUnprefixed(mvc, tenant);

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.grantedScenario())
          .doesNotContain(
              seed.ungrantedScenario(),
              seed.ungrantedSimulation(),
              seed.injectOfUngrantedSimulation(),
              seed.findingOfUngrantedSimulation());
    }
  }

  @Nested
  @DisplayName("in several tenants")
  class InSeveralTenants {

    @Test
    @DisplayName(
        "given grants held only through a group of A, should not return the documents of B")
    void given_grantsHeldOnlyThroughGroupOfA_should_notReturnTheDocumentsOfB() throws Exception {
      // Arrange
      String tenantA = helper.tenantWith(DASHBOARDS_ONLY);
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seedB = helper.seedIn(tenantB, tenantA);
      helper.index(seedB);

      // Act
      String body = helper.searchUnprefixed(mvc, tenantA + "," + tenantB);

      // Assert
      helper.assertRowExists(tenantB, scenarioRepository, seedB.grantedScenario());
      helper.assertRowExists(tenantB, exerciseRepository, seedB.grantedSimulation());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seedB.endpoint())
          .doesNotContain(
              seedB.grantedScenario(),
              seedB.grantedSimulation(),
              seedB.injectOfGrantedScenario(),
              seedB.injectOfGrantedSimulation(),
              seedB.findingOfGrantedSimulation(),
              seedB.vulnerableEndpointOfGrantedSimulation());
    }
  }
}

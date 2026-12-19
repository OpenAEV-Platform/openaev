package io.openaev.rest.dashboard;

import static io.openaev.rest.dashboard.DashboardSearchTestHelper.IDS;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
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
 * Rule: the dashboard search returns what the scenario and simulation listings show to the same
 * caller. In each tenant of the request scope, a caller holding the assessment access right (or the
 * full access capability), and an administrator, read every document of that tenant; any other
 * caller reads the scenarios and simulations it holds a grant on through a group of that tenant,
 * the documents tied to them, and the documents no grant scopes.
 *
 * <p>With the {@code MARKING} preview feature off, as on {@code main}: with it on, the search also
 * applies the capability per type and the markings of the reader scope ({@code EngineReadScope}).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("dashboard search returns what the listings show to the caller")
class DashboardSearchListingParityApiTest extends IntegrationTest {

  private static final Set<Capability> DASHBOARDS_ONLY = Set.of(Capability.ACCESS_DASHBOARDS);

  @Autowired private MockMvc mvc;
  @Autowired private DashboardSearchTestHelper helper;
  @MockitoBean private PreviewFeatureService previewFeatureService;

  @BeforeEach
  void resetIndex() throws Exception {
    // The test properties without MARKING
    when(previewFeatureService.isFeatureEnabled(any())).thenReturn(false);
    helper.reset();
  }

  @Nested
  @DisplayName("in the tenant of the request")
  class InOneTenant {

    @Test
    @DisplayName("given a grant on a simulation made from another scenario, should return it")
    void given_grantOnSimulationMadeFromAnotherScenario_should_returnIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertThatJson(body).inPath(IDS).isArray().contains(seed.grantedSimulation());
    }

    @Test
    @DisplayName("given a grant on a simulation, should return its injects and its findings")
    void given_grantOnSimulation_should_returnItsInjectsAndItsFindings() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.injectOfGrantedSimulation(), seed.findingOfGrantedSimulation());
    }

    @Test
    @DisplayName("given a grant on the scenario, should return its inject")
    void given_grantOnTheScenario_should_returnItsInject() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertThatJson(body).inPath(IDS).isArray().contains(seed.injectOfGrantedScenario());
    }

    @Test
    @DisplayName("given an inject of no scenario and no simulation, should return it")
    void given_injectOfNoScenarioAndNoSimulation_should_returnIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertThatJson(body).inPath(IDS).isArray().contains(seed.injectWithoutParent());
    }

    @Test
    @DisplayName("given the assessment access right in the tenant, should return every document")
    void given_assessmentAccessRight_should_returnEveryDocument() throws Exception {
      // Arrange
      String tenant =
          helper.tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertReturnsEveryDocument(body, seed);
    }

    @Test
    @DisplayName("given the full access capability in the tenant, should return every document")
    void given_fullAccessCapability_should_returnEveryDocument() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.BYPASS));
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertReturnsEveryDocument(body, seed);
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given an administrator, should return every document")
    void given_administrator_should_returnEveryDocument() throws Exception {
      // Arrange
      String tenant = helper.tenantWithCaller();
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertReturnsEveryDocument(body, seed);
    }

    @Test
    @DisplayName("given a caller with grants only, should return the other kinds of document")
    void given_grantsOnly_should_returnOtherKindsOfDocument() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = helper.search(mvc, tenant);

      // Assert
      assertThatJson(body).inPath(IDS).isArray().contains(seed.endpoint(), seed.grantedScenario());
    }
  }

  @Nested
  @DisplayName("in several tenants")
  class InSeveralTenants {

    @Test
    @DisplayName(
        "given the access right in tenant A only, should decide in each tenant of the scope")
    void given_accessRightInOneTenantOnly_should_decideInEachTenant() throws Exception {
      // Arrange
      String tenantA =
          helper.tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seedA = helper.seedIn(tenantA, true);
      Seed seedB = helper.seedIn(tenantB, true);
      helper.index(seedA, seedB);

      // Act
      String body = helper.searchUnprefixed(mvc, tenantA + "," + tenantB);

      // Assert: every document of tenant A, the granted ones only in tenant B.
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(
              seedA.ungrantedScenario(),
              seedA.ungrantedSimulation(),
              seedA.findingOfUngrantedSimulation(),
              seedB.grantedScenario(),
              seedB.grantedSimulation())
          .doesNotContain(
              seedB.ungrantedScenario(),
              seedB.ungrantedSimulation(),
              seedB.findingOfUngrantedSimulation());
    }

    @Test
    @DisplayName("given grants held through a group of B, should return the documents of B")
    void given_grantsHeldThroughGroupOfB_should_returnTheDocumentsOfB() throws Exception {
      // Arrange
      String tenantA = helper.tenantWith(DASHBOARDS_ONLY);
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seedB = helper.seedIn(tenantB, tenantB);
      helper.index(seedB);

      // Act
      String body = helper.searchUnprefixed(mvc, tenantA + "," + tenantB);

      // Assert
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(
              seedB.grantedScenario(),
              seedB.grantedSimulation(),
              seedB.injectOfGrantedScenario(),
              seedB.injectOfGrantedSimulation(),
              seedB.findingOfGrantedSimulation());
    }
  }

  private void assertReturnsEveryDocument(String body, Seed seed) {
    assertThatJson(body)
        .inPath(IDS)
        .isArray()
        .contains(
            seed.ungrantedScenario(),
            seed.ungrantedSimulation(),
            seed.simulationOfGrantedScenario(),
            seed.injectOfUngrantedSimulation(),
            seed.findingOfUngrantedSimulation(),
            seed.injectOfUngrantedScenario(),
            seed.vulnerableEndpointOfUngrantedSimulation());
  }
}

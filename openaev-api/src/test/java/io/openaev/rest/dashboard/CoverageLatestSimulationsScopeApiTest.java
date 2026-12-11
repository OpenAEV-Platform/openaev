package io.openaev.rest.dashboard;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.Coverage;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.Seed;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: the coverage matrix of the latest N finished simulations takes the N last ones among the
 * simulations the caller reads, with the decision of the dashboard widgets in each tenant: every
 * simulation of a tenant where the caller holds the assessment access right, the simulations it
 * holds a grant on elsewhere. {@link DashboardWidgetGrantScopeApiTest} covers the matrix without
 * the latest parameter.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("the coverage of the latest simulations reads the simulations the caller reads")
class CoverageLatestSimulationsScopeApiTest extends IntegrationTest {

  private static final Set<Capability> DASHBOARDS_ONLY = Set.of(Capability.ACCESS_DASHBOARDS);
  private static final Set<Capability> DASHBOARDS_AND_ASSESSMENT =
      Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT);
  private static final Instant FIRST_END = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant SECOND_END = Instant.parse("2026-02-01T10:00:00Z");
  private static final Instant THIRD_END = Instant.parse("2026-03-01T10:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private DashboardSearchTestHelper helper;

  @BeforeEach
  void reset() throws Exception {
    helper.reset();
  }

  @Nested
  @DisplayName("for a caller without the assessment access right")
  class WithoutAccessRight {

    @ParameterizedTest(name = "tenant prefix: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given a later simulation without grant, should count the granted simulation")
    void given_laterSimulationWithoutGrant_should_countTheGrantedSimulation(boolean prefixed)
        throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedIn(tenant, true);
      Coverage coverage = helper.seedCoverageAndIndex(tenant, seed);
      helper.finish(tenant, seed.grantedSimulation(), FIRST_END);
      helper.finish(tenant, seed.ungrantedSimulation(), SECOND_END);

      // Act
      String body = helper.coverage(mvc, tenant, prefixed, 1);

      // Assert
      assertThatJson(body).inPath(preventionTotalOf(coverage)).isArray().containsExactly(1);
    }

    @Test
    @DisplayName("given the granted simulation ended last, should count it")
    void given_grantedSimulationEndedLast_should_countIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedIn(tenant, true);
      Coverage coverage = helper.seedCoverageAndIndex(tenant, seed);
      helper.finish(tenant, seed.ungrantedSimulation(), FIRST_END);
      helper.finish(tenant, seed.grantedSimulation(), SECOND_END);

      // Act
      String body = helper.coverage(mvc, tenant, true, 1);

      // Assert
      assertThatJson(body).inPath(preventionTotalOf(coverage)).isArray().containsExactly(1);
    }
  }

  @Nested
  @DisplayName("for a caller with the assessment access right")
  class WithAccessRight {

    @Test
    @DisplayName("given the last ended simulation without grant, should count it")
    void given_lastEndedSimulationWithoutGrant_should_countIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_AND_ASSESSMENT);
      Seed seed = helper.seedIn(tenant, false);
      Coverage coverage = helper.seedCoverageAndIndex(tenant, seed);
      helper.finish(tenant, seed.ungrantedSimulation(), FIRST_END);
      // A finished simulation with no end date is not one of the latest
      helper.finish(tenant, seed.simulationOfGrantedScenario(), null);

      // Act
      String body = helper.coverage(mvc, tenant, true, 1);

      // Assert
      assertThatJson(body).inPath(preventionTotalOf(coverage)).isArray().containsExactly(1);
    }
  }

  @Nested
  @DisplayName("for a caller of several tenants")
  class InSeveralTenants {

    @Test
    @DisplayName(
        "given the access right in A and a grant only in B, should take the latest of each rule")
    void given_accessRightInAAndGrantOnlyInB_should_takeTheLatestOfEachRule() throws Exception {
      // Arrange
      String tenantA = helper.tenantWith(DASHBOARDS_AND_ASSESSMENT);
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seedA = helper.seedIn(tenantA, false);
      Seed seedB = helper.seedIn(tenantB, true);
      Coverage coverageA = helper.seedCoverageAndIndex(tenantA, seedA);
      Coverage coverageB = helper.seedCoverageAndIndex(tenantB, seedB);
      helper.finish(tenantB, seedB.grantedSimulation(), FIRST_END);
      helper.finish(tenantA, seedA.ungrantedSimulation(), SECOND_END);
      helper.finish(tenantB, seedB.ungrantedSimulation(), THIRD_END);

      // Act
      String body = helper.coverage(mvc, tenantA + "," + tenantB, false, 2);

      // Assert
      assertThatJson(body).inPath(preventionTotalOf(coverageA)).isArray().containsExactly(1);
      assertThatJson(body).inPath(preventionTotalOf(coverageB)).isArray().containsExactly(1);
    }
  }

  private static String preventionTotalOf(Coverage coverage) {
    return "$[?(@.attack_pattern_id == '" + coverage.attackPattern() + "')].prevention_total";
  }
}

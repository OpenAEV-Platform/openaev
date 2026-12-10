package io.openaev.api.graph;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_STATUS.FAILED;
import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION;
import static io.openaev.utils.fixtures.InjectExpectationFixture.createExpectationWithTypeAndStatus;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Scenario and simulation nodes of the exploration graph follow the real read grants through the
 * HTTP stack (#10301), not a test double of {@link GraphVisibility}: a caller who reads assets but
 * not assessments gets an empty slice on a scenario or a simulation, and the node once ACCESS_
 * ASSESSMENT is granted. With no tenant-wide assessment capability, a grant on one scenario shows
 * that scenario's inject in the neighbourhood of an asset and hides the inject of another scenario
 * targeting the same asset.
 */
@Transactional
@WithMockUser(isAdmin = false)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING")
@DisplayName("Exploration graph: scenario and simulation nodes follow the read grants")
class GraphAssessmentGrantApiTest extends IntegrationTest {

  private static final String NEIGHBOURHOOD = TENANT_PREFIX + "/graph/{type}/{id}/neighbourhood";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectExpectationComposer expectationComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private GrantComposer grantComposer;
  @Autowired private TestUserHolder testUserHolder;

  private String tenantId;
  private String scenarioId;
  private String simulationId;

  @BeforeEach
  void resetComposers() {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    expectationComposer.reset();
    endpointComposer.reset();
    tenantGroupComposer.reset();
    grantComposer.reset();
  }

  private void seed(Set<Capability> capabilities) throws Exception {
    tenantId =
        tenantHelper.createTenantWithCapabilities("graph-assessment-grant", capabilities).getId();
    Tenant tenant = new Tenant(tenantId);
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    scenarioComposer
        .forScenario(scenario)
        .withTenant(tenant)
        .withSimulation(exerciseComposer.forExercise(simulation).withTenant(tenant))
        .persist();
    scenarioId = scenario.getId();
    simulationId = simulation.getId();
    entityManager.flush();
    entityManager.clear();
  }

  @Test
  @DisplayName("given ASSET READ without assessment read, when opening a scenario, then no node")
  void given_noAssessmentGrant_should_returnAnEmptySliceOnAScenario() throws Exception {
    seed(Set.of(Capability.ACCESS_ASSETS));

    mvc.perform(get(NEIGHBOURHOOD, tenantId, "scenario", scenarioId).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", scenarioId).isEmpty());
  }

  @Test
  @DisplayName("given ASSET READ without assessment read, when opening a simulation, then no node")
  void given_noAssessmentGrant_should_returnAnEmptySliceOnASimulation() throws Exception {
    seed(Set.of(Capability.ACCESS_ASSETS));

    mvc.perform(get(NEIGHBOURHOOD, tenantId, "simulation", simulationId).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", simulationId).isEmpty());
  }

  @Test
  @DisplayName("given ASSET READ and assessment read, when opening a scenario, then its node")
  void given_assessmentGrant_should_showTheScenarioAndSimulationNodes() throws Exception {
    seed(Set.of(Capability.ACCESS_ASSETS, Capability.ACCESS_ASSESSMENT));

    mvc.perform(get(NEIGHBOURHOOD, tenantId, "scenario", scenarioId).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.graph_focus").value("SCENARIO:" + scenarioId))
        .andExpect(jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", scenarioId).isNotEmpty());
    mvc.perform(get(NEIGHBOURHOOD, tenantId, "simulation", simulationId).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.graph_focus").value("SIMULATION:" + simulationId))
        .andExpect(
            jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", simulationId).isNotEmpty());
  }

  @Test
  @DisplayName(
      "given a grant on one scenario only, should show only its inject around a shared asset")
  void given_grantOnOneScenario_should_showOnlyItsInjectAroundASharedAsset() throws Exception {
    // Arrange: no assessment capability; two scenarios whose injects target the same endpoint.
    tenantId =
        tenantHelper
            .createTenantWithCapabilities("graph-scenario-grant", Set.of(Capability.ACCESS_ASSETS))
            .getId();
    Tenant tenant = new Tenant(tenantId);
    Endpoint endpoint = EndpointFixture.createEndpoint();
    EndpointComposer.Composer target = endpointComposer.forEndpoint(endpoint).withTenant(tenant);
    target.persist();
    Scenario granted = ScenarioFixture.createDefaultCrisisScenario();
    Inject grantedInject = scenarioWithInjectOn(granted, tenant, target);
    Scenario other = ScenarioFixture.createDefaultCrisisScenario();
    Inject otherInject = scenarioWithInjectOn(other, tenant, target);
    grantThroughTenantGroup(
        tenant, GrantFixture.getGrantForScenario(granted, Grant.GRANT_TYPE.OBSERVER));

    // Act / Assert
    mvc.perform(get(NEIGHBOURHOOD, tenantId, "asset", endpoint.getId()).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", grantedInject.getId())
                .isNotEmpty())
        .andExpect(
            jsonPath("$.graph_nodes[?(@.node_entity_id == '%s')]", otherInject.getId()).isEmpty());
  }

  private Inject scenarioWithInjectOn(
      Scenario scenario, Tenant tenant, EndpointComposer.Composer target) {
    Inject inject = InjectFixture.getDefaultInject();
    scenarioComposer
        .forScenario(scenario)
        .withTenant(tenant)
        .withInject(
            injectComposer
                .forInject(inject)
                .withTenant(tenant)
                .withEndpoint(target)
                .withExpectation(
                    expectationComposer
                        .forExpectation(createExpectationWithTypeAndStatus(PREVENTION, FAILED))
                        .withEndpoint(target)))
        .persist();
    return inject;
  }

  private void grantThroughTenantGroup(Tenant tenant, Grant grant) {
    Group group = TenantGroupFixture.getGroup("Graph scenario grant holders");
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    tenantGroupComposer
        .forGroup(group)
        .withTenant(tenant)
        .withGrant(grantComposer.forGrant(grant))
        .persist();
    entityManager.flush();
    entityManager.clear();
    testUserHolder.refreshSecurityContext();
  }
}

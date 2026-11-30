package io.openaev.aop;

import static io.openaev.rest.channel.ChannelApi.CHANNEL_URI;
import static io.openaev.rest.channel.ChannelApi.TENANT_CHANNEL_URI;
import static io.openaev.rest.exception.TenantScopeForbiddenException.MESSAGE;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.fixtures.ScenarioFixture.createDefaultCrisisScenario;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.authorisation.AuthorisationService;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The access check reads the caller's rights in each tenant of the request scope: the tenant the
 * {@code /api/tenants/{tenantId}/} route names, or the tenants the {@code X-Tenant-Ids} header
 * selects, or the caller's memberships when the request selects none.
 *
 * <p>The caller is a member of tenants A and B and of no other tenant, and holds no right of its
 * own: each test grants the rights it is about. The thread carries no tenant when a request starts,
 * as in production.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Authorization in the request scope")
class RequestScopeAuthorizationTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private AuthorisationService authorisationService;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    scenarioComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("request-scope-authz-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("request-scope-authz-b").getId();
  }

  @Nested
  @DisplayName("A capability check")
  class CapabilityCheck {

    @Test
    @DisplayName("given the right only in B should pass when the header selects B")
    void given_rightOnlyInB_should_passWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantB)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("given the right only in B should pass on B's route")
    void given_rightOnlyInB_should_passOnBRoute() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(noTenantOnThread(get(TENANT_CHANNEL_URI, tenantB))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("given the right only in B should refuse when the header selects A")
    void given_rightOnlyInB_should_refuseWhenHeaderSelectsA() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantA)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given the right only in B should refuse on A's route")
    void given_rightOnlyInB_should_refuseOnARoute() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(noTenantOnThread(get(TENANT_CHANNEL_URI, tenantA)))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given the right only in B should refuse a scope of A and B with the scope rule")
    void given_rightOnlyInB_should_refuseScopeOfAAndBWithScopeRule() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantA + "," + tenantB))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value(MESSAGE));
    }

    @Test
    @DisplayName("given the right in A and in B should pass when the header selects A and B")
    void given_rightInAAndB_should_passWhenHeaderSelectsAAndB() throws Exception {
      // Arrange
      grant(tenantA, Capability.ACCESS_CHANNELS);
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantA + "," + tenantB)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("given the right in A and in B should pass with no selector")
    void given_rightInAAndB_should_passWithNoSelector() throws Exception {
      // Arrange
      grant(tenantA, Capability.ACCESS_CHANNELS);
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(noTenantOnThread(get(CHANNEL_URI))).andExpect(status().isOk());
    }
  }

  /**
   * A caller of the default tenant and of B, the ambient tenant being the default one: the rights
   * the access check reads are the ones of the tenant the request selects, never the default
   * tenant's.
   */
  @Nested
  @DisplayName("A capability check for a caller of the default tenant and of B")
  class CapabilityCheckForDefaultTenantAndB {

    @BeforeEach
    void memberOfDefaultTenantAndB() {
      tenantHelper.detachCurrentUserFromTenant(tenantA);
      tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName(
        "given the right only in the default tenant should refuse when the header selects B")
    void given_rightOnlyInDefaultTenant_should_refuseWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(Tenant.DEFAULT_TENANT_UUID, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantB)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given the right only in B should pass when the header selects B")
    void given_rightOnlyInB_should_passWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act + Assert
      mvc.perform(selecting(get(CHANNEL_URI), tenantB)).andExpect(status().isOk());
    }
  }

  /**
   * A caller that belongs to no tenant has a scope that names none on the route with no selector:
   * the access check decides on the caller as loaded, which counts its platform rights and its
   * administrator flag (see {@code CallerWithoutTenantMembershipTest}). The roles of its groups in
   * a tenant, the default tenant included, are not read for it.
   */
  @Nested
  @DisplayName("A capability check for a caller that belongs to no tenant")
  class CapabilityCheckForCallerOfNoTenant {

    @BeforeEach
    void memberOfNoTenant() {
      tenantHelper.detachCurrentUserFromTenant(tenantA);
      tenantHelper.detachCurrentUserFromTenant(tenantB);
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_CHANNELS})
    @DisplayName("given the right only in a default tenant group should refuse with no selector")
    void given_rightOnlyInDefaultTenantGroup_should_refuseWithNoSelector() throws Exception {
      // Act + Assert
      mvc.perform(noTenantOnThread(get(CHANNEL_URI))).andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("A grant check")
  class GrantCheck {

    @Test
    @DisplayName("given a grant only in B should read B's scenario when the header selects B")
    void given_grantOnlyInB_should_readBScenarioWhenHeaderSelectsB() throws Exception {
      // Arrange
      String scenarioId = scenarioIn(tenantB);
      groupIn(tenantB, Grant.GRANT_TYPE.OBSERVER, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert
      mvc.perform(selecting(get(SCENARIO_URI + "/{scenarioId}", scenarioId), tenantB))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("given a grant only in B should read B's scenario on B's route")
    void given_grantOnlyInB_should_readBScenarioOnBRoute() throws Exception {
      // Arrange
      String scenarioId = scenarioIn(tenantB);
      groupIn(tenantB, Grant.GRANT_TYPE.OBSERVER, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert
      mvc.perform(noTenantOnThread(get(TENANT_SCENARIO_URI + "/{scenarioId}", tenantB, scenarioId)))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("given no grant in A should refuse A's scenario when the header selects A")
    void given_noGrantInA_should_refuseAScenarioWhenHeaderSelectsA() throws Exception {
      // Arrange
      String scenarioId = scenarioIn(tenantA);

      // Act + Assert
      mvc.perform(selecting(get(SCENARIO_URI + "/{scenarioId}", scenarioId), tenantA))
          .andExpect(status().isForbidden());
    }
  }

  /**
   * A caller that belongs to no tenant has a scope that names none: a grant counts only through a
   * platform group, as its capabilities do. A group of the default tenant, which the caller does
   * not belong to, grants nothing.
   */
  @Nested
  @DisplayName("A grant check for a caller that belongs to no tenant")
  class GrantCheckForCallerOfNoTenant {

    @BeforeEach
    void memberOfNoTenant() {
      tenantHelper.detachCurrentUserFromTenant(tenantA);
      tenantHelper.detachCurrentUserFromTenant(tenantB);
    }

    @Test
    @DisplayName("given a grant only through a default tenant group should refuse with no selector")
    void given_grantOnlyThroughDefaultTenantGroup_should_refuseWithNoSelector() throws Exception {
      // Arrange
      String scenarioId = scenarioIn(Tenant.DEFAULT_TENANT_UUID);
      groupIn(
          Tenant.DEFAULT_TENANT_UUID,
          Grant.GRANT_TYPE.OBSERVER,
          scenarioId,
          Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert
      mvc.perform(noTenantOnThread(get(SCENARIO_URI + "/{scenarioId}", scenarioId)))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given a grant through a platform group should pass the access check")
    void given_grantThroughPlatformGroup_should_passTheAccessCheck() throws Exception {
      // Arrange
      String scenarioId = scenarioIn(Tenant.DEFAULT_TENANT_UUID);
      groupIn(null, Grant.GRANT_TYPE.OBSERVER, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert: the check passes, and the scope that names no tenant then finds no scenario
      mvc.perform(noTenantOnThread(get(SCENARIO_URI + "/{scenarioId}", scenarioId)))
          .andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("A simulation planner check")
  class SimulationPlannerCheck {

    @Test
    @DisplayName("given a planner grant in B should hold in a transaction scoped to B")
    void given_plannerGrantInB_should_holdInTransactionScopedToB() {
      // Arrange
      String simulationId = simulationIn(tenantB);
      groupIn(
          tenantB, Grant.GRANT_TYPE.PLANNER, simulationId, Grant.GRANT_RESOURCE_TYPE.SIMULATION);
      scopeTo(tenantB);

      // Act
      boolean planner =
          authorisationService.getSecurityExpression().isSimulationPlanner(simulationId);

      // Assert
      assertThat(planner).isTrue();
    }

    @Test
    @DisplayName("given a simulation of B should not find it in a transaction scoped to A")
    void given_simulationOfB_should_notFindItInTransactionScopedToA() {
      // Arrange
      String simulationId = simulationIn(tenantB);
      groupIn(
          tenantB, Grant.GRANT_TYPE.PLANNER, simulationId, Grant.GRANT_RESOURCE_TYPE.SIMULATION);
      scopeTo(tenantA);

      // Act + Assert
      assertThatThrownBy(
              () -> authorisationService.getSecurityExpression().isSimulationObserver(simulationId))
          .isInstanceOf(NoSuchElementException.class);
    }
  }

  // -- HELPERS --

  /**
   * A request on the route that names no tenant. The fixtures leave a tenant on the test thread;
   * production starts a request with none.
   */
  private MockHttpServletRequestBuilder noTenantOnThread(MockHttpServletRequestBuilder request) {
    TenantContext.clearCurrentTenant();
    return request;
  }

  private MockHttpServletRequestBuilder selecting(
      MockHttpServletRequestBuilder request, String tenantIds) {
    return noTenantOnThread(request).header(TENANT_IDS_HEADER, tenantIds);
  }

  private void grant(String tenantId, Capability capability) {
    tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(capability));
  }

  private String scenarioIn(String tenantId) {
    Scenario scenario = createDefaultCrisisScenario();
    scenario.setTenant(new Tenant(tenantId));
    String scenarioId = scenarioComposer.forScenario(scenario).persist().get().getId();
    entityManager.flush();
    entityManager.clear();
    return scenarioId;
  }

  private String simulationIn(String tenantId) {
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exercise.setTenant(new Tenant(tenantId));
    String simulationId = exerciseRepository.save(exercise).getId();
    entityManager.flush();
    return simulationId;
  }

  /**
   * A group of the tenant, or a platform group when {@code tenantId} is null, holding one grant,
   * whose only member is the caller.
   */
  private void groupIn(
      String tenantId,
      Grant.GRANT_TYPE grantType,
      String resourceId,
      Grant.GRANT_RESOURCE_TYPE resourceType) {
    Group group = TenantGroupFixture.getGroup("request-scope-authz-" + UUID.randomUUID());
    if (tenantId == null) {
      tenantScopedTransaction.setPlatformWriteOnCurrentTransaction();
    }
    group.setTenant(tenantId == null ? null : new Tenant(tenantId));
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    Grant grant = grantRepository.save(Grant.of(grantType, saved, resourceId, resourceType));
    saved.getGrants().add(grant);
    groupRepository.save(saved);
    entityManager.flush();
    entityManager.clear();
  }

  /** Scopes the test transaction to one tenant, with no tenant on the thread. */
  private void scopeTo(String tenantId) {
    TenantContext.clearCurrentTenant();
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenantId);
  }
}

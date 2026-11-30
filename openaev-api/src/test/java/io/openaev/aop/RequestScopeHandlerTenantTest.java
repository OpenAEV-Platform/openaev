package io.openaev.aop;

import static io.openaev.rest.asset.endpoint.EndpointApi.ENDPOINT_URI;
import static io.openaev.rest.custom_dashboard.CustomDashboardApi.CUSTOM_DASHBOARDS_URI;
import static io.openaev.rest.executor.ExecutorApi.AGENT_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.rest.injector.InjectorApi.INJECT0R_URI;
import static io.openaev.rest.role.TenantRoleApi.ROLE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.ScenarioFixture.createDefaultCrisisScenario;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.openaev.IntegrationTest;
import io.openaev.config.ExpectsEmptyScopeReads;
import io.openaev.context.TenantContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.ConnectorInstanceConfiguration;
import io.openaev.database.model.ConnectorInstanceInMemory;
import io.openaev.database.model.ConnectorType;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.integration.Integration;
import io.openaev.integration.ManagerFactory;
import io.openaev.rest.inject.form.InjectExportFromSearchRequestInput;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.search.FullTextSearchApi;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.account.ReservedServiceAccount;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.CustomDashboardFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.CustomDashboardComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A handler behind the access check reads the tenant of the request, never the ambient one: on the
 * route that names no tenant, the ambient tenant is the default one while the request selects
 * another.
 *
 * <p>The caller is a member of tenants A and B and of no other tenant, and holds only the rights a
 * test grants. The thread carries no tenant when a request starts, as in production.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Handlers behind the access check read the tenant of the request")
class RequestScopeHandlerTenantTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";
  private static final String INSTALLER_TOKEN_PATH = "/installer/openaev/token";
  private static final String INSTALLER_PATH =
      "/installer/openaev/" + Endpoint.PLATFORM_TYPE.Linux.name() + "/service";
  // A word no other fixture uses: the search matches by prefix on each term.
  private static final String SEARCH_TERM = "Brackenhandlerscope";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private CustomDashboardComposer customDashboardComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private ManagerFactory managerFactory;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    scenarioComposer.reset();
    injectComposer.reset();
    endpointComposer.reset();
    customDashboardComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("handler-tenant-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("handler-tenant-b").getId();
  }

  @AfterEach
  void clearAmbientTenant() {
    TenantContext.clearCurrentTenant();
  }

  @Nested
  @DisplayName("The agent installer")
  class AgentInstaller {

    @Test
    @DisplayName(
        "given the install right only in B should return B's token when the header selects B")
    void given_installRightOnlyInB_should_returnBTokenWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.INSTALL_AGENT);
      String tokenOfB = serviceAccountToken(tenantB);

      // Act
      String token = plainText(selecting(get(AGENT_URI + INSTALLER_TOKEN_PATH), tenantB));

      // Assert
      assertThat(token).isEqualTo(tokenOfB);
    }

    @Test
    @DisplayName(
        "given the install right only in B should build B's command when the header selects B")
    void given_installRightOnlyInB_should_buildBCommandWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.INSTALL_AGENT);
      String tokenOfB = serviceAccountToken(tenantB);

      // Act
      String command = plainText(selecting(get(AGENT_URI + INSTALLER_PATH), tenantB));

      // Assert
      assertThat(command).contains(tokenOfB);
    }

    @Test
    @DisplayName("given the install right only in A should refuse when the header selects B")
    void given_installRightOnlyInA_should_refuseWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantA, Capability.INSTALL_AGENT);
      serviceAccountToken(tenantB);

      // Act + Assert
      mvc.perform(
              selecting(get(AGENT_URI + INSTALLER_TOKEN_PATH), tenantB)
                  .accept(MediaType.TEXT_PLAIN))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("The endpoint read")
  class EndpointRead {

    @Test
    @DisplayName(
        "given the asset right only in B should read B's endpoint when the header selects B")
    void given_assetRightOnlyInB_should_readBEndpointWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_ASSETS);
      String endpointId = endpointIn(tenantB);

      // Act + Assert
      mvc.perform(selecting(get(ENDPOINT_URI + "/{endpointId}", endpointId), tenantB))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.asset_id").value(endpointId));
    }
  }

  @Nested
  @DisplayName("The instance of a connector")
  @WithMockUser(isAdmin = true)
  class ConnectorInstanceLookup {

    private ConnectorInstanceInMemory instanceOfA;
    private ConnectorInstanceInMemory instanceOfB;

    @AfterEach
    void forgetInstance() {
      if (instanceOfA != null) {
        managerFactory.getManager(tenantA).getSpawnedIntegrations().remove(instanceOfA);
      }
      if (instanceOfB != null) {
        managerFactory.getManager(tenantB).getSpawnedIntegrations().remove(instanceOfB);
      }
    }

    @Test
    @DisplayName("given an instance of B's injector should describe it when the header selects B")
    void given_instanceOfBInjector_should_describeItWhenHeaderSelectsB() throws Exception {
      // Arrange
      String injectorId = injectorIn(tenantB);
      instanceOfB = inMemoryInstanceIn(tenantB, injectorId);

      // Act + Assert
      mvc.perform(selecting(get(INJECT0R_URI + "/{injectorId}", injectorId), tenantB))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.is_verified").value(true))
          .andExpect(
              jsonPath("$.connector_instance.connector_instance_id").value(instanceOfB.getId()));
    }

    @Test
    @DisplayName("given an instance of B's injector should describe it in the list of B")
    void given_instanceOfBInjector_should_describeItInListOfB() throws Exception {
      // Arrange
      String injectorId = injectorIn(tenantB);
      instanceOfB = inMemoryInstanceIn(tenantB, injectorId);

      // Act + Assert
      mvc.perform(selecting(get(INJECT0R_URI), tenantB))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$[?(@.injector_id == '" + injectorId + "')].is_verified")
                  .value(hasItem(true)));
    }

    @Test
    @DisplayName(
        "given a built-in injector of A and of B with their own instances should describe each row"
            + " with its own instance when the header selects both")
    void given_sameInjectorIdInAAndB_should_describeEachRowWithItsOwnInstance() throws Exception {
      // Arrange
      String injectorId = UUID.randomUUID().toString();
      injectorIn(tenantA, injectorId);
      injectorIn(tenantB, injectorId);
      instanceOfA = inMemoryInstanceIn(tenantA, injectorId);
      instanceOfB = inMemoryInstanceIn(tenantB, injectorId);

      // Act + Assert
      mvc.perform(selecting(get(INJECT0R_URI), tenantA + "," + tenantB))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath(
                      "$[?(@.injector_id == '"
                          + injectorId
                          + "')].connector_instance"
                          + ".connector_instance_id")
                  .value(containsInAnyOrder(instanceOfA.getId(), instanceOfB.getId())));
    }

    private String injectorIn(String tenantId) {
      return injectorIn(tenantId, UUID.randomUUID().toString());
    }

    private String injectorIn(String tenantId, String injectorId) {
      Injector injector =
          InjectorFixture.createInjector(
              injectorId, "handler-tenant-injector", "handler-tenant-type");
      injector.setTenantId(tenantId);
      String savedId = injectorRepository.save(injector).getId();
      entityManager.flush();
      return savedId;
    }

    private ConnectorInstanceInMemory inMemoryInstanceIn(String tenantId, String injectorId) {
      ConnectorInstanceInMemory instance = new ConnectorInstanceInMemory();
      instance.setId(UUID.randomUUID().toString());
      instance.setCurrentStatus(
          io.openaev.database.model.ConnectorInstance.CURRENT_STATUS_TYPE.started);
      instance.setRequestedStatus(
          io.openaev.database.model.ConnectorInstance.REQUESTED_STATUS_TYPE.starting);
      ConnectorInstanceConfiguration configuration = new ConnectorInstanceConfiguration();
      configuration.setKey(ConnectorType.INJECTOR.getIdKeyName());
      configuration.setValue(JsonNodeFactory.instance.textNode(injectorId));
      instance.setConfigurations(Set.of(configuration));
      managerFactory
          .getManager(tenantId)
          .getSpawnedIntegrations()
          .put(instance, mock(Integration.class));
      return instance;
    }
  }

  @Nested
  @DisplayName("The full text search")
  class FullTextSearch {

    @Test
    @DisplayName("given the right only in B should count B's scenario when the header selects B")
    void given_rightOnlyInB_should_countBScenarioWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_ASSESSMENT);
      namedScenarioIn(tenantB);

      // Act + Assert
      mvc.perform(selecting(searchCount(), tenantB))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$['" + Scenario.class.getName() + "'].count").value(1));
    }

    @Test
    @DisplayName("given the right only in B should return B's scenario when the header selects B")
    void given_rightOnlyInB_should_returnBScenarioWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_ASSESSMENT);
      String scenarioId = namedScenarioIn(tenantB);

      // Act + Assert
      mvc.perform(selecting(searchResults(), tenantB))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content[*].id", hasItem(scenarioId)));
    }

    @Test
    @DisplayName("given the right only in B should count B's scenario and not A's with no selector")
    void given_rightOnlyInB_should_countBScenarioAndNotAWithNoSelector() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_ASSESSMENT);
      namedScenarioIn(tenantA);
      namedScenarioIn(tenantB);

      // Act + Assert
      mvc.perform(noTenantOnThread(searchCount()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$['" + Scenario.class.getName() + "'].count").value(1));
    }

    private MockHttpServletRequestBuilder searchCount() {
      FullTextSearchApi.SearchTerm term = new FullTextSearchApi.SearchTerm();
      term.setSearchTerm(SEARCH_TERM);
      return post(GLOBAL_SEARCH_URI)
          .contentType(MediaType.APPLICATION_JSON)
          .content(asJsonString(term))
          .with(csrf());
    }

    private MockHttpServletRequestBuilder searchResults() {
      SearchPaginationInput input = PaginationFixture.getDefault().textSearch(SEARCH_TERM).build();
      return post(GLOBAL_SEARCH_URI + "/" + Scenario.class.getName())
          .contentType(MediaType.APPLICATION_JSON)
          .content(asJsonString(input))
          .with(csrf());
    }

    private String namedScenarioIn(String tenantId) {
      Scenario scenario = createDefaultCrisisScenario();
      scenario.setName(SEARCH_TERM + " " + UUID.randomUUID());
      scenario.setTenant(new Tenant(tenantId));
      String scenarioId = scenarioComposer.forScenario(scenario).persist().get().getId();
      entityManager.flush();
      return scenarioId;
    }
  }

  @Nested
  @DisplayName("The grants of an inject export")
  class InjectGrants {

    @Test
    @DisplayName(
        "given an observer grant on B's scenario through a group of B should export its injects"
            + " when the header selects B")
    void given_observerGrantInB_should_exportScenarioInjectsWhenHeaderSelectsB() throws Exception {
      // Arrange
      String scenarioId = scenarioWithInjectIn(tenantB);
      groupIn(tenantB, Grant.GRANT_TYPE.OBSERVER, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert
      mvc.perform(selecting(exportOf(scenarioId), tenantB)).andExpect(status().isOk());
    }

    @Test
    @DisplayName(
        "given an observer grant on B's scenario through a group of A should not export its"
            + " injects when the header selects B")
    void given_observerGrantThroughGroupOfA_should_notExportBScenarioInjects() throws Exception {
      // Arrange
      String scenarioId = scenarioWithInjectIn(tenantB);
      groupIn(tenantA, Grant.GRANT_TYPE.OBSERVER, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

      // Act + Assert
      mvc.perform(selecting(exportOf(scenarioId), tenantB)).andExpect(status().isNotFound());
    }

    private MockHttpServletRequestBuilder exportOf(String scenarioId) {
      InjectExportFromSearchRequestInput input = new InjectExportFromSearchRequestInput();
      input.setSimulationOrScenarioId(scenarioId);
      input.setSearchPaginationInput(PaginationFixture.getDefault().build());
      return post(INJECT_URI + "/search/export")
          .contentType(MediaType.APPLICATION_JSON)
          .content(asJsonString(input))
          .with(csrf());
    }

    private String scenarioWithInjectIn(String tenantId) {
      Scenario scenario = createDefaultCrisisScenario();
      scenario.setTenant(new Tenant(tenantId));
      Inject inject = InjectFixture.getInjectWithoutContract();
      inject.setTenant(new Tenant(tenantId));
      String scenarioId =
          scenarioComposer
              .forScenario(scenario)
              .withInject(injectComposer.forInject(inject))
              .persist()
              .get()
              .getId();
      entityManager.flush();
      entityManager.clear();
      return scenarioId;
    }
  }

  /**
   * The bypass of a tenant decides on its own where the capabilities it expands to do not: handing
   * out the bypass itself on a role.
   */
  @Nested
  @DisplayName("The tenant bypass")
  class TenantBypass {

    @Test
    @DisplayName(
        "given the bypass only in B should hand it out on a role of B when the header selects B")
    void given_bypassOnlyInB_should_handItOutOnRoleOfBWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.BYPASS);

      // Act + Assert
      mvc.perform(selecting(roleWithBypass(), tenantB)).andExpect(status().isOk());
    }

    @Test
    @DisplayName(
        "given the bypass only in A should not hand it out on a role of B when the header selects B")
    void given_bypassOnlyInA_should_notHandItOutOnRoleOfBWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantA, Capability.BYPASS);
      grant(tenantB, Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);

      // Act + Assert
      mvc.perform(selecting(roleWithBypass(), tenantB)).andExpect(status().isBadRequest());
    }

    private MockHttpServletRequestBuilder roleWithBypass() {
      RoleInput input =
          new RoleInput(
              "handler-tenant-role-" + UUID.randomUUID(), null, Set.of(Capability.BYPASS));
      return post(ROLE_URI)
          .contentType(MediaType.APPLICATION_JSON)
          .content(asJsonString(input))
          .with(csrf());
    }
  }

  @Nested
  @DisplayName("A by-id read with a scope that names no tenant")
  @WithMockUser(isAdmin = true)
  @ExpectsEmptyScopeReads("a caller with no membership reads no row of any tenant")
  class EmptyScopeByIdRead {

    @Test
    @DisplayName("given a caller of no tenant should not read a scenario of the default tenant")
    void given_callerOfNoTenant_should_notReadDefaultTenantScenario() throws Exception {
      // Arrange
      Scenario scenario = createDefaultCrisisScenario();
      scenario.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String scenarioId = scenarioComposer.forScenario(scenario).persist().get().getId();
      entityManager.flush();
      withoutMembership();

      // Act + Assert
      mvc.perform(noTenantOnThread(get(SCENARIO_URI + "/{scenarioId}", scenarioId)))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given a caller of no tenant should not read a simulation of the default tenant")
    void given_callerOfNoTenant_should_notReadDefaultTenantSimulation() throws Exception {
      // Arrange
      Exercise exercise = ExerciseFixture.createDefaultExercise();
      exercise.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String simulationId = exerciseRepository.save(exercise).getId();
      entityManager.flush();
      withoutMembership();

      // Act + Assert
      mvc.perform(noTenantOnThread(get(EXERCISE_URI + "/{exerciseId}", simulationId)))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given a caller of no tenant should not read an inject of the default tenant")
    void given_callerOfNoTenant_should_notReadDefaultTenantInject() throws Exception {
      // Arrange
      Inject inject = InjectFixture.getInjectWithoutContract();
      inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String injectId = injectComposer.forInject(inject).persist().get().getId();
      entityManager.flush();
      withoutMembership();

      // Act + Assert
      mvc.perform(noTenantOnThread(get(INJECT_URI + "/{injectId}", injectId)))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName(
        "given a caller of no tenant should not read a custom dashboard of the default tenant")
    void given_callerOfNoTenant_should_notReadDefaultTenantCustomDashboard() throws Exception {
      // Arrange
      CustomDashboard dashboard = CustomDashboardFixture.createDefaultCustomDashboard();
      dashboard.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String dashboardId =
          customDashboardComposer.forCustomDashboard(dashboard).persist().get().getId();
      entityManager.flush();
      withoutMembership();

      // Act + Assert
      mvc.perform(
              noTenantOnThread(get(CUSTOM_DASHBOARDS_URI + "/{customDashboardId}", dashboardId)))
          .andExpect(status().isNotFound());
    }

    private void withoutMembership() {
      tenantHelper.detachCurrentUserFromTenant(tenantA);
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      assertThat(
              jdbc.queryForList(
                  "SELECT tenant_id FROM users_tenants WHERE user_id = ?",
                  String.class,
                  testUserHolder.get().getId()))
          .as("precondition: the caller is a member of no tenant")
          .isEmpty();
    }
  }

  // -- HELPERS --

  /**
   * A request on the route that names no tenant. The fixtures leave a tenant on the test thread;
   * production starts a request with none.
   */
  private MockHttpServletRequestBuilder noTenantOnThread(MockHttpServletRequestBuilder request) {
    TenantContext.clearCurrentTenant();
    assertThat(TenantContext.hasCurrentTenant()).as("precondition: no ambient tenant").isFalse();
    return request;
  }

  private MockHttpServletRequestBuilder selecting(
      MockHttpServletRequestBuilder request, String tenantIds) {
    return noTenantOnThread(request).header(TENANT_IDS_HEADER, tenantIds);
  }

  private String plainText(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request.accept(MediaType.TEXT_PLAIN))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private void grant(String tenantId, Capability capability) {
    tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(capability));
  }

  private String serviceAccountToken(String tenantId) {
    agentServiceAccountPrivilegeService.ensurePrivilegedUserExists(
        TxCtx.forTenant(tenantId), tenantId);
    entityManager.flush();
    entityManager.clear();
    return jdbc.queryForObject(
        "SELECT t.token_value FROM tokens t JOIN users u ON u.user_id = t.token_user"
            + " WHERE lower(u.user_email) = lower(?) ORDER BY t.token_created_at LIMIT 1",
        String.class,
        ReservedServiceAccount.AGENT.emailPattern().formatted(tenantId));
  }

  private String endpointIn(String tenantId) {
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setTenant(new Tenant(tenantId));
    String endpointId = endpointComposer.forEndpoint(endpoint).persist().get().getId();
    entityManager.flush();
    return endpointId;
  }

  /** A group of the tenant holding one grant, whose only member is the caller. */
  private void groupIn(
      String tenantId,
      Grant.GRANT_TYPE grantType,
      String resourceId,
      Grant.GRANT_RESOURCE_TYPE resourceType) {
    Group group = TenantGroupFixture.getGroup("handler-tenant-" + UUID.randomUUID());
    group.setTenant(new Tenant(tenantId));
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    Grant grant = grantRepository.save(Grant.of(grantType, saved, resourceId, resourceType));
    saved.getGrants().add(grant);
    groupRepository.save(saved);
    entityManager.flush();
    entityManager.clear();
  }
}

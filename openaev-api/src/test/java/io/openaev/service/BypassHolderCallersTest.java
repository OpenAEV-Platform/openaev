package io.openaev.service;

import static io.openaev.api.groups.TenantGroupApi.TENANT_GROUP_URI;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.group.form.GroupGrantInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.xtmone.XtmOneClient;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * A holder of BYPASS that is not the root administrator, on the prefixed route of its tenant,
 * through the callers of {@code User#isAdminOrBypass}: the endpoints that require user admin
 * privileges, the grants a caller may hand out, and the list filters that let a holder of the
 * access right read every row. A tenant BYPASS counts in its tenant only.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("A BYPASS holder that is not the root administrator")
class BypassHolderCallersTest extends IntegrationTest {

  private static final String DEFAULT_AGENTS_URI =
      TENANT_PREFIX + "/autonomous-runs/default-agents";
  private static final String DEFAULT_AGENTS_BODY = "{\"agent_ids\":[],\"agent_modes\":{}}";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;
  @MockitoBean private XtmOneClient xtmOneClient;

  private ResultActions putDefaultAgents(String tenantId) throws Exception {
    return mvc.perform(
        put(DEFAULT_AGENTS_URI.replace("{tenantId}", tenantId))
            .contentType(MediaType.APPLICATION_JSON)
            .content(DEFAULT_AGENTS_BODY)
            .with(csrf()));
  }

  private ResultActions addObserverGrant(String tenantId, Group group, Scenario scenario)
      throws Exception {
    GroupGrantInput input = new GroupGrantInput();
    input.setName(Grant.GRANT_TYPE.OBSERVER);
    input.setResourceType(Grant.GRANT_RESOURCE_TYPE.SCENARIO);
    input.setResourceId(scenario.getId());
    return mvc.perform(
        post(TENANT_GROUP_URI.replace("{tenantId}", tenantId) + "/" + group.getId() + "/grants")
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private Scenario scenarioIn(String tenantId) {
    return scenarioComposer
        .forScenario(ScenarioFixture.getScenario())
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  private Group groupIn(String tenantId) {
    return tenantGroupComposer
        .forGroup(TenantGroupFixture.getGroup("grantee-" + UUID.randomUUID()))
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  /** A platform group, tenant IS NULL, holding BYPASS, that the current mock user belongs to. */
  private void grantPlatformBypassToCaller() {
    User caller = testUserHolder.get();
    var group = PlatformGroupFixture.getPlatformGroup("bypass-" + UUID.randomUUID());
    group.setUsers(List.of(caller));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "bypass-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("Endpoints that require user admin privileges")
  class UserAdminPrivileges {

    @Test
    @DisplayName("A tenant BYPASS passes in its tenant")
    void given_tenantBypass_should_passInItsTenant() throws Exception {
      // Arrange
      String tenant =
          tenantHelper
              .createTenantWithCapabilities("bypass-admin-a", Set.of(Capability.BYPASS))
              .getId();

      // Act + Assert
      putDefaultAgents(tenant).andExpect(status().isOk());
    }

    @Test
    @DisplayName("A tenant BYPASS gives nothing in another tenant of the caller")
    void given_tenantBypassInA_should_notPassInB() throws Exception {
      // Arrange
      tenantHelper.createTenantWithCapabilities("bypass-admin-a2", Set.of(Capability.BYPASS));
      String tenantB =
          tenantHelper
              .createTenantWithCapabilities(
                  "bypass-admin-b", Set.of(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES))
              .getId();

      // Act + Assert
      putDefaultAgents(tenantB).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("A platform BYPASS passes in a tenant of the caller")
    void given_platformBypass_should_passInATenant() throws Exception {
      // Arrange
      String tenant = tenantHelper.createTenantWithCurrentUser("bypass-admin-platform").getId();
      grantPlatformBypassToCaller();

      // Act + Assert
      putDefaultAgents(tenant).andExpect(status().isOk());
    }
  }

  @Nested
  @DisplayName("Grants a caller hands out")
  class GrantsHandedOut {

    @Test
    @DisplayName("A tenant BYPASS may grant a resource it holds no grant on, in its tenant")
    void given_tenantBypass_should_addGrantInItsTenant() throws Exception {
      // Arrange
      String tenant =
          tenantHelper
              .createTenantWithCapabilities("bypass-grant-a", Set.of(Capability.BYPASS))
              .getId();
      Scenario scenario = scenarioIn(tenant);
      Group group = groupIn(tenant);
      entityManager.flush();
      entityManager.clear();

      // Act
      String response =
          addObserverGrant(tenant, group, scenario)
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThat((List<?>) JsonPath.read(response, "$.group_grants")).hasSize(1);
    }

    @Test
    @DisplayName("A tenant BYPASS in A grants nothing in B, where it holds no BYPASS")
    void given_tenantBypassInA_should_refuseGrantInB() throws Exception {
      // Arrange
      tenantHelper.createTenantWithCapabilities("bypass-grant-a2", Set.of(Capability.BYPASS));
      String tenantB =
          tenantHelper
              .createTenantWithCapabilities(
                  "bypass-grant-b", Set.of(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES))
              .getId();
      Scenario scenario = scenarioIn(tenantB);
      Group group = groupIn(tenantB);
      entityManager.flush();
      entityManager.clear();

      // Act + Assert
      addObserverGrant(tenantB, group, scenario).andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("List filters of the holders of the access right")
  class ListFilters {

    @Test
    @DisplayName("A platform BYPASS lists every scenario of the tenant, with no grant on it")
    void given_platformBypass_should_listEveryScenarioOfTheTenant() throws Exception {
      // Arrange
      String tenant = tenantHelper.createTenantWithCurrentUser("bypass-list-platform").getId();
      Scenario scenario = scenarioIn(tenant);
      entityManager.flush();
      grantPlatformBypassToCaller();

      // Act
      String response =
          mvc.perform(get(TENANT_SCENARIO_URI.replace("{tenantId}", tenant)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThat((List<String>) JsonPath.read(response, "$[*].scenario_id"))
          .contains(scenario.getId());
    }

    @Test
    @DisplayName("A tenant BYPASS in A lists nothing of the scenarios of B, with no grant on them")
    void given_tenantBypassInA_should_notListScenariosOfB() throws Exception {
      // Arrange
      tenantHelper.createTenantWithCapabilities("bypass-list-a", Set.of(Capability.BYPASS));
      String tenantB =
          tenantHelper
              .createTenantWithCapabilities("bypass-list-b", Set.of(Capability.ACCESS_ASSETS))
              .getId();
      Scenario scenario = scenarioIn(tenantB);
      entityManager.flush();
      entityManager.clear();

      // Act
      String response =
          mvc.perform(get(TENANT_SCENARIO_URI.replace("{tenantId}", tenantB)))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThat(response).doesNotContain(scenario.getId());
    }
  }
}

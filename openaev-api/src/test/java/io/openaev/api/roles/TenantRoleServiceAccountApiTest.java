package io.openaev.api.roles;

import static io.openaev.api.roles.TenantRoleServiceAccountApi.TENANT_ROLE_SERVICE_ACCOUNT_COUNT_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Service accounts of a tenant role")
class TenantRoleServiceAccountApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  @BeforeEach
  void resetComposers() {
    tenantRoleComposer.reset();
    tenantGroupComposer.reset();
    userComposer.reset();
  }

  private TenantRoleComposer.Composer newRole() {
    return tenantRoleComposer.forRole(TenantRoleFixture.getRole());
  }

  private TenantGroupComposer.Composer newGroup(TenantRoleComposer.Composer role) {
    return tenantGroupComposer.forGroup(TenantGroupFixture.getGroup()).withRole(role);
  }

  private String countUri(String roleId) {
    return tenantUri(TENANT_ROLE_SERVICE_ACCOUNT_COUNT_URI).replace("{roleId}", roleId);
  }

  private String getCount(String roleId) throws Exception {
    entityManager.flush();
    entityManager.clear();
    return mvc.perform(get(countUri(roleId)))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  @Nested
  @DisplayName("Read")
  class Read {

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given a role of two groups, should count each service account once")
    void given_roleOfTwoGroups_should_countEachServiceAccountOnce() throws Exception {
      // -------- Arrange --------
      TenantRoleComposer.Composer role = newRole();
      TenantGroupComposer.Composer firstGroup = newGroup(role);
      TenantGroupComposer.Composer secondGroup = newGroup(role);
      userComposer
          .forUser(UserFixture.getServiceAccount("b-account@unittests.invalid"))
          .withGroup(firstGroup)
          .withGroup(secondGroup)
          .persist();
      userComposer
          .forUser(UserFixture.getServiceAccount("a-account@unittests.invalid"))
          .withGroup(secondGroup)
          .persist();
      userComposer.forUser(UserFixture.getUserWithDefaultEmail()).withGroup(firstGroup).persist();

      // -------- Act --------
      String response = getCount(role.get().getId());

      // -------- Assert --------
      assertThatJson(response).node("service_account_count").isEqualTo(2);
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given a role held by standard users only, should count none")
    void given_roleWithoutServiceAccount_should_countNone() throws Exception {
      // -------- Arrange --------
      TenantRoleComposer.Composer role = newRole();
      userComposer
          .forUser(UserFixture.getUserWithDefaultEmail())
          .withGroup(newGroup(role))
          .persist();

      // -------- Act --------
      String response = getCount(role.get().getId());

      // -------- Assert --------
      assertThatJson(response).node("service_account_count").isEqualTo(0);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("Given a role of another tenant, should return 404")
    void given_roleOfAnotherTenant_should_returnNotFound() throws Exception {
      // -------- Arrange --------
      String otherTenantId =
          tenantIsolationHelper.createTenantWithCurrentUser("role-accounts-other").getId();
      TenantRoleComposer.Composer role = newRole().withTenant(new Tenant(otherTenantId)).persist();
      // Written now: the request below is scoped to the default tenant and would refuse the insert.
      entityManager.flush();
      entityManager.clear();

      // -------- Act & Assert --------
      // tenantUri() picks any tenant of the caller, who belongs to both here.
      mvc.perform(
              get(
                  TENANT_ROLE_SERVICE_ACCOUNT_COUNT_URI,
                  Tenant.DEFAULT_TENANT_UUID,
                  role.get().getId()))
          .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser
    @DisplayName("Given no capability on users, groups and roles, should be forbidden")
    void given_noAccessCapability_should_beForbidden() throws Exception {
      // -------- Arrange --------
      TenantRoleComposer.Composer role = newRole().persist();

      // -------- Act & Assert --------
      mvc.perform(get(countUri(role.get().getId()))).andExpect(status().isForbidden());
    }
  }
}

package io.openaev.rest.role;

import static io.openaev.api.platform.roles.PlatformRoleApi.PLATFORM_ROLES_URI;
import static io.openaev.rest.exception.PrivilegeGrantException.UNHELD_CAPABILITIES;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Platform Role API")
public class PlatformRoleApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private RoleRepository roleRepository;
  @Autowired private GroupRepository groupRepository;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private UserComposer userComposer;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @Nested
  @DisplayName("Create")
  class Create {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should create a platform role")
    void given_managePlatform_should_createRole() throws Exception {
      // -------- Arrange --------
      RoleInput input =
          new RoleInput(
              "NewPlatformRole",
              "A description",
              Set.of(Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES));

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_ROLES_URI)
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isCreated())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertNotNull(JsonPath.read(response, "$.role_id"));
      assertEquals("NewPlatformRole", JsonPath.read(response, "$.role_name"));
      assertEquals("A description", JsonPath.read(response, "$.role_description"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to create")
    void given_accessPlatform_should_forbidCreate() throws Exception {
      // -------- Arrange --------
      RoleInput input =
          new RoleInput("Forbidden", "desc", Set.of(Capability.ACCESS_PLATFORM_SETTINGS));

      // -------- Act & Assert --------
      mvc.perform(
              post(PLATFORM_ROLES_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should be forbidden to assign unowned capabilities")
    void given_managePlatform_should_forbidCreateWithUnownedCapabilities() throws Exception {
      // -------- Arrange --------
      RoleInput input =
          new RoleInput("Forbidden", "desc", Set.of(Capability.ACCESS_PLATFORM_SETTINGS));

      // -------- Act & Assert --------
      mvc.perform(
              post(PLATFORM_ROLES_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, Capability.BYPASS})
    @DisplayName(
        "Given a platform manager whose BYPASS only comes from a tenant, should refuse to grant it platform-wide")
    void given_platformManagerHoldingTenantBypass_should_forbidGrantingBypassPlatformWide()
        throws Exception {
      // The mock user puts platform-only capabilities in a platform group and BYPASS — which is
      // tenant-scoped too — in a tenant group. The caller therefore clears the endpoint's access
      // check while holding BYPASS in one tenant only.
      RoleInput input = new RoleInput("Escalated", "desc", Set.of(Capability.BYPASS));

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_ROLES_URI)
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isBadRequest())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      // Naming BYPASS proves the escalation guard refused it, not the access-control aspect,
      // which would have produced a 403 with no body.
      assertEquals(UNHELD_CAPABILITIES, JsonPath.read(response, "$.message"));
      List<String> refused = JsonPath.read(response, "$.errors.children.message.errors");
      assertTrue(refused.contains(Capability.BYPASS.name()));
    }
  }

  @Nested
  @DisplayName("Read")
  class Read {

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should find platform role by ID")
    void given_accessPlatform_should_findRoleById() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("FindMeRole"))
              .persist()
              .get();

      // -------- Act --------
      String response =
          mvc.perform(
                  get(PLATFORM_ROLES_URI + "/" + role.getId())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(role.getId(), JsonPath.read(response, "$.role_id"));
      assertEquals("FindMeRole", JsonPath.read(response, "$.role_name"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should expose capabilities in the output")
    void given_accessPlatform_should_returnCapabilities() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("CapaRole"))
              .persist()
              .get();

      // -------- Act --------
      String response =
          mvc.perform(
                  get(PLATFORM_ROLES_URI + "/" + role.getId())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<String> caps = JsonPath.read(response, "$.role_capabilities");
      assertTrue(caps.contains(Capability.ACCESS_PLATFORM_SETTINGS.name()));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should search platform roles with pagination")
    void given_accessPlatform_should_searchRoles() throws Exception {
      // -------- Arrange --------
      platformRoleComposer
          .forPlatformRole(PlatformRoleFixture.getPlatformRole("PSearch1"))
          .persist();
      platformRoleComposer
          .forPlatformRole(PlatformRoleFixture.getPlatformRole("PSearch2"))
          .persist();

      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(10);
      input.setPage(0);

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_ROLES_URI + "/search")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      int total = JsonPath.read(response, "$.totalElements");
      assertTrue(total >= 2);
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should find platform roles by IDs")
    void given_accessPlatform_should_findByIds() throws Exception {
      // -------- Arrange --------
      Role role1 =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("FindById1"))
              .persist()
              .get();
      Role role2 =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("FindById2"))
              .persist()
              .get();

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_ROLES_URI + "/find")
                      .content(asJsonString(List.of(role1.getId(), role2.getId())))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<Map<String, Object>> roles = JsonPath.read(response, "$");
      assertEquals(2, roles.size());
    }

    @Test
    @WithMockUser
    @DisplayName("Given no capabilities, should be forbidden to read")
    void given_noCapabilities_should_forbidRead() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("NotReadable"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              get(PLATFORM_ROLES_URI + "/" + role.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Update")
  class Update {

    // The caller holds the capability the role it writes carries.
    @Test
    @WithMockUser(
        withCapabilities = {
          Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.ACCESS_PLATFORM_SETTINGS
        })
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should update a platform role")
    void given_managePlatform_should_updateRole() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("OldRoleName"))
              .persist()
              .get();

      RoleInput input =
          new RoleInput(
              "UpdatedRoleName",
              "Updated desc",
              Set.of(Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES));

      // -------- Act --------
      String response =
          mvc.perform(
                  put(PLATFORM_ROLES_URI + "/" + role.getId())
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals("UpdatedRoleName", JsonPath.read(response, "$.role_name"));
      assertEquals("Updated desc", JsonPath.read(response, "$.role_description"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given a platform role polluted with a tenant-only capability, update should drop it"
            + " instead of rejecting the payload")
    void given_pollutedPlatformRole_should_dropOutOfScopeCapabilityOnUpdate() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "Polluted",
                      Set.of(
                          Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES,
                          Capability.ACCESS_ASSETS)))
              .persist()
              .get();

      RoleInput input =
          new RoleInput(
              "Healed",
              "healed",
              Set.of(Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, Capability.ACCESS_ASSETS));

      // -------- Act --------
      mvc.perform(
              put(PLATFORM_ROLES_URI + "/" + role.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());

      // -------- Assert --------
      entityManager.flush();
      entityManager.clear();
      Role reloaded = roleRepository.findById(role.getId()).orElseThrow();
      assertFalse(
          reloaded.getCapabilities().contains(Capability.ACCESS_ASSETS),
          "the tenant-only capability should have been dropped");
      assertTrue(
          reloaded.getCapabilities().contains(Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to update")
    void given_accessPlatform_should_forbidUpdate() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("NotUpdatable"))
              .persist()
              .get();

      RoleInput input =
          new RoleInput("Forbidden", "forbidden", Set.of(Capability.ACCESS_PLATFORM_SETTINGS));

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_ROLES_URI + "/" + role.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should be forbidden to update with unowned capabilities")
    void given_managePlatform_should_forbidUpdateWithUnownedCapabilities() throws Exception {
      // -------- Arrange --------
      // The update adds a capability the caller does not hold to a role it may write.
      Role role =
          platformRoleComposer
              .forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "NotUpdatable", Set.of(Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES)))
              .persist()
              .get();

      RoleInput input =
          new RoleInput("Forbidden", "forbidden", Set.of(Capability.ACCESS_PLATFORM_SETTINGS));

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_ROLES_URI + "/" + role.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("Delete")
  class Delete {

    // The caller holds the capability the role it writes carries.
    @Test
    @WithMockUser(
        withCapabilities = {
          Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.ACCESS_PLATFORM_SETTINGS
        },
        autoJoinDefaultTenant = true)
    @DisplayName("Given DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, should delete a platform role")
    void given_deletePlatform_should_deleteRole() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("ToDeleteRole"))
              .persist()
              .get();
      entityManager.flush();

      // -------- Act --------
      mvc.perform(
              delete(PLATFORM_ROLES_URI + "/" + role.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // -------- Assert --------
      entityManager.flush();
      entityManager.clear();
      assertFalse(
          roleRepository.findById(role.getId()).filter(r -> r.getTenant() == null).isPresent());
    }

    // The caller holds the capability the role it writes carries.
    @Test
    @WithMockUser(
        withCapabilities = {
          Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.ACCESS_PLATFORM_SETTINGS
        },
        autoJoinDefaultTenant = true)
    @DisplayName(
        "Given DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, should delete a role still attached to a group")
    void given_deletePlatform_should_deleteRoleAttachedToGroup() throws Exception {
      // -------- Arrange --------
      // Role is the unmapped inverse side of groups_roles, so nothing detaches the join row on its
      // own and the delete would break on the foreign key.
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("AttachedToDeleteRole"))
              .persist()
              .get();
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("GroupHoldingDeletedRole"))
              .persist()
              .get();
      group.setRoles(new ArrayList<>(List.of(role)));
      groupRepository.save(group);
      entityManager.flush();

      // -------- Act --------
      mvc.perform(
              delete(PLATFORM_ROLES_URI + "/" + role.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // -------- Assert --------
      entityManager.flush();
      entityManager.clear();
      assertFalse(roleRepository.findById(role.getId()).isPresent());
      assertTrue(groupRepository.findById(group.getId()).orElseThrow().getRoles().isEmpty());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, should return 404 when deleting nonexistent")
    void given_deletePlatform_should_return404() throws Exception {
      mvc.perform(
              delete(PLATFORM_ROLES_URI + "/nonexistent")
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to delete")
    void given_managePlatform_should_forbidDelete() throws Exception {
      // -------- Arrange --------
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("NotDeletable"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              delete(PLATFORM_ROLES_URI + "/" + role.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Service accounts")
  class ServiceAccounts {

    private static final String SERVICE_ACCOUNTS_URI =
        PLATFORM_ROLES_URI + "/{roleId}/service-accounts";

    private Role persistPlatformRole(String name) {
      return platformRoleComposer
          .forPlatformRole(PlatformRoleFixture.getPlatformRole(name))
          .persist()
          .get();
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given a role of a platform group, should return its service accounts only")
    void given_roleOfPlatformGroup_should_returnServiceAccountsOnly() throws Exception {
      // -------- Arrange --------
      userComposer.reset();
      PlatformRoleComposer.Composer role =
          platformRoleComposer.forPlatformRole(
              PlatformRoleFixture.getPlatformRole("RoleWithServiceAccount"));
      PlatformGroupComposer.Composer group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("ServiceAccountGroup"))
              .withRole(role);
      String serviceAccountId =
          userComposer
              .forUser(UserFixture.getServiceAccount("platform-account@unittests.invalid"))
              .withGroup(group)
              .persist()
              .get()
              .getId();
      userComposer.forUser(UserFixture.getUserWithDefaultEmail()).withGroup(group).persist();
      // Flushed here, in the scope of the test: a request starts from a cleared one
      roleRepository.flush();

      // -------- Act --------
      String response =
          mvc.perform(get(SERVICE_ACCOUNTS_URI, role.get().getId()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(List.of(serviceAccountId), JsonPath.read(response, "$[*].user_id"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given a role of no group, should return an empty list")
    void given_roleOfNoGroup_should_returnEmptyList() throws Exception {
      // -------- Arrange --------
      String roleId = persistPlatformRole("UnusedRole").getId();

      // -------- Act --------
      String response =
          mvc.perform(get(SERVICE_ACCOUNTS_URI, roleId))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(List.of(), JsonPath.read(response, "$"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given a tenant role id, should return 404")
    void given_tenantRoleId_should_returnNotFound() throws Exception {
      // -------- Arrange --------
      String roleId =
          tenantRoleComposer.forRole(TenantRoleFixture.getRole()).persist().get().getId();
      roleRepository.flush();

      // -------- Act & Assert --------
      mvc.perform(get(SERVICE_ACCOUNTS_URI, roleId)).andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser
    @DisplayName("Given no capability on platform users, groups and roles, should be forbidden")
    void given_noAccessCapability_should_beForbidden() throws Exception {
      // -------- Arrange --------
      String roleId = persistPlatformRole("ForbiddenRole").getId();

      // -------- Act & Assert --------
      mvc.perform(get(SERVICE_ACCOUNTS_URI, roleId)).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given no Enterprise Edition license, should be forbidden")
    void given_noEnterpriseLicense_should_beForbidden() throws Exception {
      // -------- Arrange --------
      String roleId = persistPlatformRole("UnlicensedRole").getId();
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);

      // -------- Act & Assert --------
      mvc.perform(get(SERVICE_ACCOUNTS_URI, roleId)).andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Isolation")
  @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
  class Isolation {

    @Test
    @DisplayName("Tenant roles should not appear in platform role search")
    void given_tenantRoleExists_should_notAppearInPlatformSearch() throws Exception {
      // -------- Arrange --------
      tenantRoleComposer.forRole(TenantRoleFixture.getRole("TenantOnlyRole")).persist();
      // Flushed here, in the scope of the test: a request starts from a cleared one
      roleRepository.flush();

      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(100);
      input.setPage(0);
      input.setTextSearch("TenantOnlyRole");

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_ROLES_URI + "/search")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(Integer.valueOf(0), JsonPath.read(response, "$.totalElements"));
    }
  }
}

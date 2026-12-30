package io.openaev.rest.group;

import static io.openaev.api.groups.PlatformGroupApi.PLATFORM_GROUPS_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.groups.PlatformGroupUpdateRolesInput;
import io.openaev.api.groups.PlatformGroupUpdateUsersInput;
import io.openaev.api.groups.dto.PlatformGroupInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterGroup;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utilstest.GroupFixtureWriter;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Platform Group API")
public class PlatformGroupApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private GroupRepository groupRepository;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private GroupFixtureWriter groupFixtureWriter;
  @Autowired private RoleRepository roleRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @Nested
  @DisplayName("Create")
  class Create {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should create a platform group")
    void given_managePlatform_should_createGroup() throws Exception {
      // -------- Arrange --------
      PlatformGroupInput input = new PlatformGroupInput("PlatformNewGroup", "A description", false);

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_GROUPS_URI)
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isCreated())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertNotNull(JsonPath.read(response, "$.platform_group_id"));
      assertEquals("PlatformNewGroup", JsonPath.read(response, "$.platform_group_name"));
      assertEquals("A description", JsonPath.read(response, "$.platform_group_description"));
      assertEquals(false, JsonPath.read(response, "$.group_default_user_assign"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES with default assign true, should create with flag")
    void given_managePlatform_should_createGroupWithDefaultAssign() throws Exception {
      // -------- Arrange --------
      PlatformGroupInput input =
          new PlatformGroupInput("AutoAssignGroup", "Auto assign desc", true);

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_GROUPS_URI)
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isCreated())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertNotNull(JsonPath.read(response, "$.platform_group_id"));
      assertEquals("AutoAssignGroup", JsonPath.read(response, "$.platform_group_name"));
      assertEquals(true, JsonPath.read(response, "$.group_default_user_assign"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to create")
    void given_accessPlatform_should_forbidCreate() throws Exception {
      // -------- Arrange --------
      PlatformGroupInput input = new PlatformGroupInput("Forbidden", "desc", false);

      // -------- Act & Assert --------
      mvc.perform(
              post(PLATFORM_GROUPS_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Read")
  class Read {

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should find platform group by ID")
    void given_accessPlatform_should_findGroupById() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("FindMe"))
              .persist()
              .get();

      // -------- Act --------
      String response =
          mvc.perform(
                  get(PLATFORM_GROUPS_URI + "/" + group.getId())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(group.getId(), JsonPath.read(response, "$.platform_group_id"));
      assertEquals("FindMe", JsonPath.read(response, "$.platform_group_name"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should search platform groups with pagination")
    void given_accessPlatform_should_searchGroups() throws Exception {
      // -------- Arrange --------
      platformGroupComposer
          .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("PSearch1"))
          .persist();
      platformGroupComposer
          .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("PSearch2"))
          .persist();

      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(10);
      input.setPage(0);

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_GROUPS_URI + "/search")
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
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should return user IDs")
    void given_accessPlatform_should_returnUserIds() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("UsersGroup"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              get(PLATFORM_GROUPS_URI + "/" + group.getId() + "/users")
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES, should return platform role IDs")
    void given_accessPlatform_should_returnPlatformRoleIds() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("RolesGroup"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              get(PLATFORM_GROUPS_URI + "/" + group.getId() + "/platform-roles")
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());
    }

    @Test
    @WithMockUser
    @DisplayName("Given no capabilities, should be forbidden to read")
    void given_noCapabilities_should_forbidRead() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("NotReadable"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              get(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Update")
  class Update {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should update a platform group")
    void given_managePlatform_should_updateGroup() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("OldName"))
              .persist()
              .get();

      PlatformGroupInput input = new PlatformGroupInput("NewName", "New desc", false);

      // -------- Act --------
      String response =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + group.getId())
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals("NewName", JsonPath.read(response, "$.platform_group_name"));
      assertEquals("New desc", JsonPath.read(response, "$.platform_group_description"));
      assertEquals(false, JsonPath.read(response, "$.group_default_user_assign"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should forbid making a group with unowned role capabilities the default one")
    void given_managePlatform_should_forbidDefaultAssignOnGroupWithUnownedCapabilities()
        throws Exception {
      // -------- Arrange --------
      // Enrolling every future user into that group would hand out ACCESS_PLATFORM_SETTINGS.
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("DefaultAssignForbidden"))
              .persist()
              .get();
      Role role =
          platformRoleComposer
              .forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "RoleForDefaultAssign", Set.of(Capability.ACCESS_PLATFORM_SETTINGS)))
              .persist()
              .get();
      group.setRoles(new ArrayList<>(List.of(role)));
      groupRepository.save(group);

      PlatformGroupInput input = new PlatformGroupInput("DefaultAssignForbidden", "desc", true);

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should still rename an already-default group carrying unowned capabilities")
    void given_managePlatform_should_allowRenamingAlreadyDefaultGroup() throws Exception {
      // -------- Arrange --------
      // Only the transition to default is an escalation; an already-flagged group stays editable.
      // The group is written whole, under the platform-write marker, as it was committed before
      // the request that renames it.
      Group alreadyDefault = PlatformGroupFixture.getPlatformGroup("AlreadyDefault");
      alreadyDefault.setDefaultUserAssignation(true);
      Group group =
          platformGroupComposer
              .forPlatformGroup(alreadyDefault)
              .withRole(
                  platformRoleComposer.forPlatformRole(
                      PlatformRoleFixture.getPlatformRole(
                          "RoleForAlreadyDefault", Set.of(Capability.ACCESS_PLATFORM_SETTINGS))))
              .persist()
              .get();

      PlatformGroupInput input = new PlatformGroupInput("AlreadyDefaultRenamed", "desc", true);

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should toggle default assign")
    void given_managePlatform_should_toggleDefaultAssignOnUpdate() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("ToggleGroup"))
              .persist()
              .get();

      PlatformGroupInput inputEnable = new PlatformGroupInput("ToggleGroup", "desc", true);

      // -------- Act — enable --------
      String responseEnabled =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + group.getId())
                      .content(asJsonString(inputEnable))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert — enabled --------
      assertEquals(true, JsonPath.read(responseEnabled, "$.group_default_user_assign"));

      // -------- Act — disable --------
      PlatformGroupInput inputDisable = new PlatformGroupInput("ToggleGroup", "desc", false);

      String responseDisabled =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + group.getId())
                      .content(asJsonString(inputDisable))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert — disabled --------
      assertEquals(false, JsonPath.read(responseDisabled, "$.group_default_user_assign"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should update platform group users")
    void given_managePlatform_should_updateGroupUsers() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("UserUpdateGroup"))
              .persist()
              .get();
      String userId = testUserHolder.get().getId();

      PlatformGroupUpdateUsersInput input = new PlatformGroupUpdateUsersInput(List.of(userId));

      // -------- Act --------
      String response =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + group.getId() + "/users")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<String> userIds = JsonPath.read(response, "$");
      assertTrue(userIds.contains(userId));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should update platform group roles")
    void given_managePlatform_should_updateGroupRoles() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("RoleUpdateGroup"))
              .persist()
              .get();
      Role role =
          platformRoleComposer
              .forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "AssignRole", Set.of(Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES)))
              .persist()
              .get();

      PlatformGroupUpdateRolesInput input =
          new PlatformGroupUpdateRolesInput(List.of(role.getId()));

      // -------- Act --------
      String response =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + group.getId() + "/platform-roles")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<String> roleIds = JsonPath.read(response, "$");
      assertTrue(roleIds.contains(role.getId()));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should forbid assigning platform roles with unowned capabilities")
    void given_managePlatform_should_forbidUpdateGroupRolesWithUnownedCapabilities()
        throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("RoleUpdateGroupForbidden"))
              .persist()
              .get();
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("AssignRoleForbidden"))
              .persist()
              .get();
      PlatformGroupUpdateRolesInput input =
          new PlatformGroupUpdateRolesInput(List.of(role.getId()));

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_GROUPS_URI + "/" + group.getId() + "/platform-roles")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES, should forbid assigning users to group with unowned role capabilities")
    void given_managePlatform_should_forbidUpdateGroupUsersWithUnownedRoleCapabilities()
        throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("UserUpdateGroupForbidden"))
              .persist()
              .get();
      Role role =
          platformRoleComposer
              .forPlatformRole(PlatformRoleFixture.getPlatformRole("RoleForUserUpdateForbidden"))
              .persist()
              .get();
      group.setRoles(new ArrayList<>(List.of(role)));
      groupRepository.save(group);

      PlatformGroupUpdateUsersInput input =
          new PlatformGroupUpdateUsersInput(List.of(testUserHolder.get().getId()));

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_GROUPS_URI + "/" + group.getId() + "/users")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to update")
    void given_accessPlatform_should_forbidUpdate() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("NotUpdatable"))
              .persist()
              .get();

      PlatformGroupInput input = new PlatformGroupInput("Forbidden", "forbidden", false);

      // -------- Act & Assert --------
      mvc.perform(
              put(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Delete")
  class Delete {

    @Test
    @WithMockUser(withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, should delete a platform group")
    void given_deletePlatform_should_deleteGroup() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("ToDelete"))
              .persist()
              .get();
      entityManager.flush();

      // -------- Act --------
      mvc.perform(
              delete(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // -------- Assert --------
      entityManager.flush();
      entityManager.clear();
      assertFalse(
          groupRepository.findById(group.getId()).filter(g -> g.getTenant() == null).isPresent());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, should return 404 when deleting nonexistent")
    void given_deletePlatform_should_return404() throws Exception {
      mvc.perform(
              delete(PLATFORM_GROUPS_URI + "/nonexistent")
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES only, should be forbidden to delete")
    void given_managePlatform_should_forbidDelete() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("NotDeletable"))
              .persist()
              .get();

      // -------- Act & Assert --------
      mvc.perform(
              delete(PLATFORM_GROUPS_URI + "/" + group.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Roles a platform group can hold")
  class PlatformRolesOnly {

    private Role tenantRoleOfAnotherTenant(Set<Capability> capabilities) throws Exception {
      Tenant otherTenant = tenantIsolationHelper.createTenant("platform-group-roles-other");
      Role role = TenantRoleFixture.getRole("RoleOfAnotherTenant", capabilities);
      role.setTenant(entityManager.getReference(Tenant.class, otherTenant.getId()));
      roleRepository.saveAndFlush(role);
      return role;
    }

    private long linksOf(String groupId) {
      entityManager.flush();
      return ((Number)
              entityManager
                  .createNativeQuery("SELECT count(*) FROM groups_roles WHERE group_id = :id")
                  .setParameter("id", groupId)
                  .getSingleResult())
          .longValue();
    }

    private void assertRolesRefused(String groupId, String... roleIds) throws Exception {
      int status =
          mvc.perform(
                  put(PLATFORM_GROUPS_URI + "/" + groupId + "/platform-roles")
                      .content(asJsonString(new PlatformGroupUpdateRolesInput(List.of(roleIds))))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();
      assertEquals(0, linksOf(groupId), "groups_roles holds a link for the platform group");
      assertEquals(404, status);
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("Given an administrator and a role of another tenant, should answer not found")
    void given_administratorAndRoleOfAnotherTenant_should_answerNotFound() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("GroupWithTenantRole"))
              .persist()
              .get();
      Role role = tenantRoleOfAnotherTenant(Set.of(Capability.ACCESS_ASSETS));

      // -------- Act & Assert --------
      assertRolesRefused(group.getId(), role.getId());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName(
        "Given the management capability and a role of another tenant, should answer not found")
    void given_managePlatformAndRoleOfAnotherTenant_should_answerNotFound() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("GroupWithEmptyTenantRole"))
              .persist()
              .get();
      // No capability: the capability check has nothing to refuse, only the scope of the role does
      Role role = tenantRoleOfAnotherTenant(Set.of());

      // -------- Act & Assert --------
      assertRolesRefused(group.getId(), role.getId());
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName(
        "Given a platform role next to a role of another tenant, should link neither of them")
    void given_platformRoleNextToRoleOfAnotherTenant_should_linkNeither() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("GroupWithMixedRoles"))
              .persist()
              .get();
      Role platformRole =
          platformRoleComposer
              .forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "MixedPlatformRole", Set.of(Capability.ACCESS_PLATFORM_SETTINGS)))
              .persist()
              .get();
      Role role = tenantRoleOfAnotherTenant(Set.of(Capability.ACCESS_ASSETS));

      // -------- Act & Assert --------
      assertRolesRefused(group.getId(), platformRole.getId(), role.getId());
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("Given an unknown role id, should answer not found")
    void given_unknownRoleId_should_answerNotFound() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("GroupWithUnknownRole"))
              .persist()
              .get();

      // -------- Act & Assert --------
      assertRolesRefused(group.getId(), UUID.randomUUID().toString());
    }
  }

  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
  class Isolation {

    @Test
    @DisplayName("Tenant groups should not appear in platform group search")
    void given_tenantGroupExists_should_notAppearInPlatformSearch() throws Exception {
      // -------- Arrange --------
      Group tenantGroup = TenantGroupFixture.getGroup("TenantOnlyGroup");
      tenantGroup.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      groupFixtureWriter.save(tenantGroup);

      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(100);
      input.setPage(0);
      input.setTextSearch("TenantOnlyGroup");

      // -------- Act --------
      String response =
          mvc.perform(
                  post(PLATFORM_GROUPS_URI + "/search")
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

    @Test
    @DisplayName("Platform group should be accessible regardless of tenant context")
    void given_platformGroup_should_beAccessibleFromAnyContext() throws Exception {
      // -------- Arrange --------
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("SharedAccessGroup"))
              .persist()
              .get();

      // -------- Act & Assert — platform group is always readable via platform API --------
      String response =
          mvc.perform(
                  get(PLATFORM_GROUPS_URI + "/" + group.getId())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals(group.getId(), JsonPath.read(response, "$.platform_group_id"));
      assertEquals("SharedAccessGroup", JsonPath.read(response, "$.platform_group_name"));
    }
  }

  @Nested
  @DisplayName("Service accounts filter")
  class ServiceAccountFilter {

    @Autowired private UserComposer userComposer;

    private User serviceAccount() {
      User user =
          getUser("Service", "Account", "api-service-" + UUID.randomUUID() + "@filigran.io");
      user.setType(UserType.SERVICE);
      return userComposer.forUser(user).persist().get();
    }

    private User person() {
      return userComposer
          .forUser(getUser("Standard", "Person", "person-" + UUID.randomUUID() + "@filigran.io"))
          .persist()
          .get();
    }

    private void groupWithMembers(String name, User... members) {
      Group group =
          platformGroupComposer
              .forPlatformGroup(PlatformGroupFixture.getPlatformGroup(name))
              .persist()
              .get();
      group.getUsers().addAll(List.of(members));
      groupRepository.save(group);
    }

    private String searchWith(String value) throws Exception {
      return searchWith(FilterOperator.eq, FilterMode.or, value);
    }

    private String searchWith(FilterOperator operator, FilterMode mode, String... values)
        throws Exception {
      Filter filter = new Filter();
      filter.setId("service-accounts");
      filter.setKey("service_accounts");
      filter.setOperator(operator);
      filter.setMode(mode);
      filter.setValues(List.of(values));
      FilterGroup filterGroup = new FilterGroup();
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));
      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(100);
      input.setPage(0);
      input.setFilterGroup(filterGroup);

      return mvc.perform(
              post(PLATFORM_GROUPS_URI + "/search")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given WITH, should return only the groups that contain a service account")
    void given_with_should_return_groups_with_a_service_account() throws Exception {
      // -------- Arrange --------
      groupWithMembers("SvcGroupWith", serviceAccount(), person());
      groupWithMembers("PlainGroupWith", person());

      // -------- Act --------
      String response = searchWith("WITH");

      // -------- Assert --------
      List<String> names = JsonPath.read(response, "$.content[*].platform_group_name");
      assertTrue(names.contains("SvcGroupWith"));
      assertFalse(names.contains("PlainGroupWith"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given WITHOUT, should return only the groups with no service account")
    void given_without_should_return_groups_without_a_service_account() throws Exception {
      // -------- Arrange --------
      groupWithMembers("SvcGroupWithout", serviceAccount());
      groupWithMembers("PlainGroupWithout", person());

      // -------- Act --------
      String response = searchWith("WITHOUT");

      // -------- Assert --------
      List<String> names = JsonPath.read(response, "$.content[*].platform_group_name");
      assertTrue(names.contains("PlainGroupWithout"));
      assertFalse(names.contains("SvcGroupWithout"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Group", "Role"})
    @WithMockUser
    @DisplayName("Given the filterable schema, should offer the filter with equals and not equals")
    void given_schema_should_offer_the_filter(String entity) throws Exception {
      // -------- Act --------
      String response =
          mvc.perform(
                  post("/api/schemas/" + entity)
                      .param("filterableOnly", "true")
                      .content(asJsonString(List.of("service_accounts")))
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      assertEquals(
          List.of("WITH", "WITHOUT"), JsonPath.read(response, "$[0].schema_property_values"));
      assertEquals(
          List.of("eq", "not_eq"),
          JsonPath.read(response, "$[0].schema_property_override_operators"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given both values in AND mode, should return no group")
    void given_both_values_in_and_mode_should_return_no_group() throws Exception {
      // -------- Arrange --------
      groupWithMembers("SvcGroupAnd", serviceAccount());
      groupWithMembers("PlainGroupAnd", person());

      // -------- Act --------
      String response = searchWith(FilterOperator.eq, FilterMode.and, "WITH", "WITHOUT");

      // -------- Assert --------
      assertEquals(Integer.valueOf(0), JsonPath.read(response, "$.totalElements"));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given both values in OR mode, should return every group")
    void given_both_values_in_or_mode_should_return_every_group() throws Exception {
      // -------- Arrange --------
      groupWithMembers("SvcGroupOr", serviceAccount());
      groupWithMembers("PlainGroupOr", person());

      // -------- Act --------
      String response = searchWith(FilterOperator.eq, FilterMode.or, "WITH", "WITHOUT");

      // -------- Assert --------
      List<String> names = JsonPath.read(response, "$.content[*].platform_group_name");
      assertTrue(names.containsAll(List.of("SvcGroupOr", "PlainGroupOr")));
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_PLATFORM_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given not equals both values in OR mode, should still exclude both")
    void given_not_equals_both_values_should_return_no_group() throws Exception {
      // -------- Arrange --------
      groupWithMembers("SvcGroupNeq", serviceAccount());
      groupWithMembers("PlainGroupNeq", person());

      // -------- Act --------
      String response = searchWith(FilterOperator.not_eq, FilterMode.or, "WITH", "WITHOUT");

      // -------- Assert --------
      assertEquals(Integer.valueOf(0), JsonPath.read(response, "$.totalElements"));
    }
  }
}

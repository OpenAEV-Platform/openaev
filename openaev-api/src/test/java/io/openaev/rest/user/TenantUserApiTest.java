package io.openaev.rest.user;

import static io.openaev.rest.user.TenantUserApi.TENANT_USER_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterGroup;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enforcement of the tenant users, groups and roles triad on the user endpoints, the resource with
 * no API test of its own. The equivalent coverage for groups and roles lives in TenantGroupApiTest
 * and TenantRoleApiTest.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Tenant User API")
public class TenantUserApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private io.openaev.service.UserService userService;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantRepository tenantRepository;

  private static UserInput userInput() {
    return UserInput.builder()
        .email("capability-" + UUID.randomUUID() + "@filigran.io")
        .firstname("Capability")
        .lastname("Test")
        .plainPassword(UserFixture.RAW_PASSWORD)
        .tagIds(List.of())
        .tenantIds(List.of())
        .build();
  }

  private String createUser() throws Exception {
    String response =
        mvc.perform(
                post(tenantUri(TENANT_USER_URI))
                    .content(asJsonString(userInput()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.user_id");
  }

  @Nested
  @DisplayName("Account type")
  class AccountType {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("The search returns the type of a service account")
    void given_serviceAccount_should_returnItsTypeInTheSearch() throws Exception {
      // Arrange
      String email = "tenant-service-" + UUID.randomUUID() + "@filigran.io";
      UserInput input =
          UserInput.builder()
              .email(email)
              .firstname("Service")
              .lastname("Account")
              .tagIds(List.of())
              .type(UserType.SERVICE)
              .build();
      mvc.perform(
              post(tenantUri(TENANT_USER_URI))
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Act
      String response =
          mvc.perform(
                  post(tenantUri(TENANT_USER_URI) + "/search")
                      .content(asJsonString(PaginationFixture.simpleTextSearch(email)))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertEquals(
          List.of(UserType.SERVICE.name()), JsonPath.read(response, "$.content[*].user_type"));
    }
  }

  @Nested
  @DisplayName("Tier enforcement")
  class TierEnforcement {

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("ACCESS reads the list but cannot create")
    void given_accessOnly_should_readButNotCreate() throws Exception {
      mvc.perform(get(tenantUri(TENANT_USER_URI)).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().is2xxSuccessful());

      mvc.perform(
              post(tenantUri(TENANT_USER_URI))
                  .content(asJsonString(userInput()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("MANAGE creates but cannot delete")
    void given_manage_should_createButNotDelete() throws Exception {
      String userId = createUser();

      mvc.perform(delete(tenantUri(TENANT_USER_URI) + "/" + userId).with(csrf()))
          .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("DELETE covers the whole chain, parents included")
    void given_delete_should_createAndDelete() throws Exception {
      String userId = createUser();

      mvc.perform(delete(tenantUri(TENANT_USER_URI) + "/" + userId).with(csrf()))
          .andExpect(status().is2xxSuccessful());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.ACCESS_ASSETS})
    @DisplayName("An unrelated capability reaches nothing")
    void given_unrelatedCapability_should_beForbidden() throws Exception {
      mvc.perform(get(tenantUri(TENANT_USER_URI)).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("No credential operation")
  class NoCredentialOperation {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("A profile update carries neither a password nor an address")
    void given_credentialFieldsInUpdate_should_beIgnored() throws Exception {
      String userId = createUser();
      String originalEmail = userService.user(userId).getEmail();
      String newPassword = "smuggled24!@";
      UserInput withCredentials =
          UserInput.builder()
              .email("smuggle-" + UUID.randomUUID() + "@filigran.io")
              .firstname("Smuggle")
              .lastname("Test")
              .plainPassword(newPassword)
              .tagIds(List.of())
              .tenantIds(List.of())
              .build();

      mvc.perform(
              put(tenantUri(TENANT_USER_URI) + "/" + userId)
                  .content(asJsonString(withCredentials))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      assertFalse(
          userService.isUserPasswordValid(userService.user(userId), newPassword),
          "A profile update set the user's password");
      assertEquals(originalEmail, userService.user(userId).getEmail());
    }
  }

  @Nested
  @DisplayName("Privilege boundary")
  class PrivilegeBoundary {

    private UserInput adminInput() {
      return UserInput.builder()
          .email("promoted-" + UUID.randomUUID() + "@filigran.io")
          .firstname("Promoted")
          .lastname("Test")
          .plainPassword(UserFixture.RAW_PASSWORD)
          .tagIds(List.of())
          .admin(true)
          .tenantIds(List.of())
          .build();
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("Managing users does not allow minting a platform administrator")
    void given_adminFlagRequested_should_beForbidden() throws Exception {
      mvc.perform(
              post(tenantUri(TENANT_USER_URI))
                  .content(asJsonString(adminInput()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("Managing users does not allow promoting an existing member")
    void given_adminFlagOnUpdate_should_beForbidden() throws Exception {
      String userId = createUser();

      mvc.perform(
              put(tenantUri(TENANT_USER_URI) + "/" + userId)
                  .content(asJsonString(adminInput()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());

      assertFalse(
          userService.user(userId).isAdmin(), "A tenant update promoted a platform administrator");
    }
  }

  @Nested
  @DisplayName("Split from tenant settings")
  class SplitFromTenantSettings {

    @Test
    @WithMockUser(withCapabilities = {Capability.DELETE_TENANT_SETTINGS})
    @DisplayName("Tenant settings alone no longer reaches the user endpoints")
    void given_tenantSettingsOnly_should_beForbidden() throws Exception {
      // The whole point of the split: DELETE_TENANT_SETTINGS resolves its parents too, so this
      // covers the three tiers at once.
      mvc.perform(get(tenantUri(TENANT_USER_URI)).accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isForbidden());

      mvc.perform(
              post(tenantUri(TENANT_USER_URI))
                  .content(asJsonString(userInput()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("Cross-tenant isolation")
  class CrossTenantIsolation {

    private String seedUserInTenant(String tenantId) {
      User user = userRepository.save(UserFixture.getUserWithDefaultEmail());
      tenantRepository.addUserToTenant(user.getId(), tenantId);
      return user.getId();
    }

    @Test
    @WithMockUser
    @DisplayName("A user created in tenant X is not readable from tenant Y")
    void given_userInTenantX_should_notBeReadableFromTenantY() throws Exception {
      // Identical capabilities on both sides: only the tenant-scoped role assignment may decide.
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              java.util.Set.of(
                  Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES,
                  Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", java.util.Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));

      String userId = seedUserInTenant(tenantX.getId());

      int status =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/users/" + userId)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      assertTrue(
          status == 403 || status == 404,
          "Expected 403 or 404 but got " + status + " - cross-tenant user read was NOT blocked");
    }

    @Test
    @WithMockUser
    @DisplayName("Listing in tenant Y never returns tenant X's users")
    void given_userInTenantX_should_notBeListedInTenantY() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              java.util.Set.of(
                  Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES,
                  Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", java.util.Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));

      // Seeded directly (JPA save + tenant-join insert), not through the create endpoint:
      // creating under tenant X's path would set the tenant scope (TxCtx) to X on this test's
      // wrapping transaction, and the list call below sets it to Y - the aspect refuses a scope
      // change within one transaction (see TenantScopeTransactionAspect). Seeding bypasses that
      // entirely.
      User user = userRepository.save(UserFixture.getUserWithDefaultEmail());
      tenantRepository.addUserToTenant(user.getId(), tenantX.getId());
      String userId = user.getId();

      entityManager.flush();
      entityManager.clear();

      String listResponse =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/users")
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals(
          0,
          JsonPath.<List<String>>read(listResponse, "$[?(@.user_id == '" + userId + "')]").size(),
          "Tenant X's user leaked into tenant Y's list");
    }
  }

  @Nested
  @DisplayName("Account type filter")
  class AccountTypeFilter {

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES})
    @DisplayName("Given SERVICE, should return only the service accounts of the tenant")
    void given_service_should_return_only_service_accounts() throws Exception {
      // -------- Arrange --------
      UserInput service =
          UserInput.builder()
              .email("filter-service-" + UUID.randomUUID() + "@filigran.io")
              .firstname("Service")
              .lastname("Account")
              .tagIds(List.of())
              .type(UserType.SERVICE)
              .build();
      mvc.perform(
              post(tenantUri(TENANT_USER_URI))
                  .content(asJsonString(service))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      createUser();

      Filter filter = new Filter();
      filter.setId("account-type");
      filter.setKey("user_type");
      filter.setOperator(FilterOperator.eq);
      filter.setValues(List.of(UserType.SERVICE.name()));
      FilterGroup filterGroup = new FilterGroup();
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));
      SearchPaginationInput input = new SearchPaginationInput();
      input.setSize(100);
      input.setPage(0);
      input.setFilterGroup(filterGroup);

      // -------- Act --------
      String response =
          mvc.perform(
                  post(tenantUri(TENANT_USER_URI) + "/search")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<String> types = JsonPath.read(response, "$.content[*].user_type");
      assertFalse(types.isEmpty());
      assertTrue(types.stream().allMatch(UserType.SERVICE.name()::equals));
    }
  }
}

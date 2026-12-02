package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.database.model.User.ADMIN_UUID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.user.form.player.PlayerBulkProcessingInput;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.service.UserService;
import io.openaev.service.account.AbstractPrivilegeService;
import io.openaev.service.account.AdminPrivilegeService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * The profile of a platform administrator and its membership of a tenant are not written by a user
 * manager of that tenant. Two kinds of administrator are covered: the root user (its flag is set)
 * and a member of the platform Administrators group (its flag is not set). A member who is neither
 * is written as before: that is the control of each route and method.
 *
 * <p>Each case runs through the real route, on both the non-prefixed and the tenant-prefixed path,
 * with the real access check. The effect is read by SQL on the rows, never from the status.
 *
 * <p>Not {@code @Transactional}: a refused write answers a non-2xx status, and the rule depends on
 * the transaction boundary of the request. The rows a test writes for its targets and for the root
 * user are restored or deleted in {@link #restore}. The callers and their groups, which the test
 * annotation creates, go with the database restore of the test class.
 */
@DisplayName("Tenant user write on a platform administrator")
public class TenantUserAdminTargetApiTest extends IntegrationTest {

  private static final String BEFORE_PGP = "before-key";
  private static final String BEFORE_PHONE = "+33100000000";
  private static final String BEFORE_PHONE2 = "+33100000001";
  private static final String BEFORE_FIRSTNAME = "BeforeFirstname";
  private static final String AFTER_PGP = "after-key";
  private static final String AFTER_PHONE = "+33200000000";
  private static final String AFTER_PHONE2 = "+33200000001";
  private static final String AFTER_FIRSTNAME = "AfterFirstname";

  private static final String PLATFORM_ADMIN_GROUP_ID =
      AdminPrivilegeService.PLATFORM_ADMIN_ACCESS.groupId();
  private static final String DEFAULT_ADMIN_GROUP_ID =
      AbstractPrivilegeService.getUUIDFromName(
          AdminPrivilegeService.ADMIN_ACCESS.groupId(), DEFAULT_TENANT_UUID);

  private enum Target {
    ROOT_ADMIN,
    ADMIN_GROUP_MEMBER,
    PLAIN_MEMBER
  }

  /** What the write tenant holds for a target before the call. */
  private record Seed(
      String userId, String tenantId, String tagId, String organizationId, String groupId) {}

  /** The rows of the root user before the test, put back after it. */
  private record RootRows(
      String firstname,
      String lastname,
      String phone,
      String phone2,
      String pgpKey,
      List<String> tags,
      List<String> organizations,
      List<String> tenants,
      List<String> groups) {}

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  private RootRows rootRows;
  private final List<String> seededUsers = new ArrayList<>();
  private final List<String> seededTags = new ArrayList<>();
  private final List<String> seededOrganizations = new ArrayList<>();
  private final List<String> seededGroups = new ArrayList<>();
  private final List<String> createdTenants = new ArrayList<>();
  private final List<String> platformGroupCallers = new ArrayList<>();

  @BeforeEach
  void snapshotTheRootUser() {
    rootRows =
        new RootRows(
            jdbc.queryForObject(
                "SELECT user_firstname FROM users WHERE user_id = ?", String.class, ADMIN_UUID),
            jdbc.queryForObject(
                "SELECT user_lastname FROM users WHERE user_id = ?", String.class, ADMIN_UUID),
            jdbc.queryForObject(
                "SELECT user_phone FROM users WHERE user_id = ?", String.class, ADMIN_UUID),
            jdbc.queryForObject(
                "SELECT user_phone2 FROM users WHERE user_id = ?", String.class, ADMIN_UUID),
            jdbc.queryForObject(
                "SELECT user_pgp_key FROM users WHERE user_id = ?", String.class, ADMIN_UUID),
            links("users_tags", "tag_id", ADMIN_UUID),
            links("users_organizations", "organization_id", ADMIN_UUID),
            links("users_tenants", "tenant_id", ADMIN_UUID),
            links("users_groups", "group_id", ADMIN_UUID));
  }

  /**
   * Every block runs, whatever an earlier one did: a failing cleanup must not leave the root user
   * changed for the next test. The first failure is rethrown at the end.
   */
  @AfterEach
  void restore() {
    List<Throwable> failures = new ArrayList<>();
    // Rows of the root user first, then what the test created.
    attempt(
        failures,
        () ->
            jdbc.update(
                "UPDATE users SET user_firstname = ?, user_lastname = ?, user_phone = ?,"
                    + " user_phone2 = ?, user_pgp_key = ? WHERE user_id = ?",
                rootRows.firstname(),
                rootRows.lastname(),
                rootRows.phone(),
                rootRows.phone2(),
                rootRows.pgpKey(),
                ADMIN_UUID));
    attempt(failures, () -> putBack("users_tags", "tag_id", ADMIN_UUID, rootRows.tags()));
    attempt(
        failures,
        () ->
            putBack(
                "users_organizations", "organization_id", ADMIN_UUID, rootRows.organizations()));
    attempt(failures, () -> putBack("users_tenants", "tenant_id", ADMIN_UUID, rootRows.tenants()));
    attempt(failures, () -> putBack("users_groups", "group_id", ADMIN_UUID, rootRows.groups()));
    for (String userId : seededUsers) {
      attempt(
          failures,
          () -> {
            jdbc.update("DELETE FROM users_groups WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users_tags WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users_organizations WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users WHERE user_id = ?", userId);
          });
    }
    for (String groupId : seededGroups) {
      attempt(
          failures,
          () -> {
            jdbc.update("DELETE FROM users_groups WHERE group_id = ?", groupId);
            jdbc.update("DELETE FROM groups WHERE group_id = ?", groupId);
          });
    }
    for (String organizationId : seededOrganizations) {
      attempt(
          failures,
          () -> {
            jdbc.update(
                "DELETE FROM users_organizations WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE organization_id = ?", organizationId);
          });
    }
    for (String tagId : seededTags) {
      attempt(
          failures,
          () -> {
            jdbc.update("DELETE FROM users_tags WHERE tag_id = ?", tagId);
            jdbc.update("DELETE FROM tags WHERE tag_id = ?", tagId);
          });
    }
    for (String callerId : platformGroupCallers) {
      attempt(failures, () -> jdbc.update("DELETE FROM users_groups WHERE user_id = ?", callerId));
    }
    attempt(failures, () -> tenantMembershipCacheManager.evict(ADMIN_UUID, DEFAULT_TENANT_UUID));
    attempt(
        failures,
        () -> tenantIsolationHelper.deleteCommittedTenants(createdTenants.toArray(String[]::new)));
    seededUsers.clear();
    seededGroups.clear();
    seededOrganizations.clear();
    seededTags.clear();
    createdTenants.clear();
    platformGroupCallers.clear();
    if (!failures.isEmpty()) {
      RuntimeException first = new RuntimeException("cleanup failed", failures.getFirst());
      failures.stream().skip(1).forEach(first::addSuppressed);
      throw first;
    }
  }

  private static void attempt(List<Throwable> failures, Runnable block) {
    try {
      block.run();
    } catch (RuntimeException e) {
      failures.add(e);
    }
  }

  // -- UPDATE, non-prefixed route (the caller's only tenant is the default tenant) --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A user manager does not update the profile of the root administrator")
  void given_userManagerOfDefaultTenant_should_notUpdateRootAdmin() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A user manager does not update the profile of a member of the Administrators group")
  void given_userManagerOfDefaultTenant_should_notUpdateAdminGroupMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A user manager updates the profile of a plain member")
  void given_userManagerOfDefaultTenant_should_updatePlainMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  // -- UPDATE, tenant-prefixed route on a tenant the administrator belongs to --

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X does not update the profile of the root administrator")
  void given_userManagerOfTenantX_should_notUpdateRootAdmin() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, tenantX);

    int status = updateThrough(tenantRoute(tenantX, seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X does not update the profile of a member of the Administrators"
          + " group")
  void given_userManagerOfTenantX_should_notUpdateAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, tenantX);

    int status = updateThrough(tenantRoute(tenantX, seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X updates the profile of a plain member")
  void given_userManagerOfTenantX_should_updatePlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = updateThrough(tenantRoute(tenantX, seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  // -- DETACH, non-prefixed route --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A user manager does not detach the root administrator from the tenant")
  void given_userDeleterOfDefaultTenant_should_notDetachRootAdmin() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A user manager does not detach a member of the Administrators group from the tenant")
  void given_userDeleterOfDefaultTenant_should_notDetachAdminGroupMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A user manager detaches a plain member from the tenant")
  void given_userDeleterOfDefaultTenant_should_detachPlainMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertDetached(seed, status);
  }

  // -- DETACH, tenant-prefixed route --

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X does not detach the root administrator from it")
  void given_userDeleterOfTenantX_should_notDetachRootAdmin() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, tenantX);

    int status = detachThrough(tenantRoute(tenantX, seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X does not detach a member of the Administrators group from it")
  void given_userDeleterOfTenantX_should_notDetachAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, tenantX);

    int status = detachThrough(tenantRoute(tenantX, seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X detaches a plain member from it")
  void given_userDeleterOfTenantX_should_detachPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = detachThrough(tenantRoute(tenantX, seed.userId()));

    assertDetached(seed, status);
  }

  // -- PLATFORM ADMINISTRATORS ARE EQUAL AMONG THEMSELVES --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group updates the profile of the root administrator")
  void given_adminGroupMemberCaller_should_updateRootAdmin() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A member of the Administrators group updates the profile of the root administrator, on the"
          + " tenant route")
  void given_adminGroupMemberCaller_should_updateRootAdminOnTenantRoute() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updateThrough(tenantRoute(DEFAULT_TENANT_UUID, seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group detaches the root administrator")
  void given_adminGroupMemberCaller_should_detachRootAdmin() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertDetached(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A member of the Administrators group detaches the root administrator, on the tenant route")
  void given_adminGroupMemberCaller_should_detachRootAdminOnTenantRoute() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = detachThrough(tenantRoute(DEFAULT_TENANT_UUID, seed.userId()));

    assertDetached(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group updates the profile of a plain member")
  void given_adminGroupMemberCaller_should_updatePlainMember() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @DisplayName("The root administrator updates a member of the Administrators group")
  void given_rootCaller_should_updateAdminGroupMember() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(tenantRoute(DEFAULT_TENANT_UUID, seed.userId()), seed, root);

    assertProfileUpdated(seed, status);
  }

  @Test
  @DisplayName("The root administrator detaches a member of the Administrators group")
  void given_rootCaller_should_detachAdminGroupMember() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(tenantRoute(DEFAULT_TENANT_UUID, seed.userId()), root);

    assertDetached(seed, status);
  }

  // -- A TENANT ADMINISTRATOR IS NOT A PLATFORM ADMINISTRATOR --

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("An administrator of the tenant does not update the profile of the root user")
  void given_tenantAdminOfDefaultTenant_should_notUpdateRootAdmin() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("An administrator of the tenant does not detach the root user from it")
  void given_tenantAdminOfDefaultTenant_should_notDetachRootAdmin() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("An administrator of the tenant updates the profile of a plain member")
  void given_tenantAdminOfDefaultTenant_should_updatePlainMember() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("An administrator of the tenant detaches a plain member from it")
  void given_tenantAdminOfDefaultTenant_should_detachPlainMember() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertDetached(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("An administrator of tenant X does not update the profile of the root user")
  void given_tenantAdminOfTenantX_should_notUpdateRootAdmin() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.BYPASS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, tenantX);

    int status = updateThrough(tenantRoute(tenantX, seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("An administrator of tenant X does not detach the root user from it")
  void given_tenantAdminOfTenantX_should_notDetachRootAdmin() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.BYPASS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, tenantX);

    int status = detachThrough(tenantRoute(tenantX, seed.userId()));

    assertStillAttached(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("An administrator of tenant X updates the profile of a plain member")
  void given_tenantAdminOfTenantX_should_updatePlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.BYPASS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = updateThrough(tenantRoute(tenantX, seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("An administrator of tenant X detaches a plain member from it")
  void given_tenantAdminOfTenantX_should_detachPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.BYPASS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = detachThrough(tenantRoute(tenantX, seed.userId()));

    assertDetached(seed, status);
  }

  // -- PLAYER DELETE, which detaches the player from the tenant --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not delete a member of the Administrators group")
  void given_playerManagerOfDefaultTenant_should_notDeleteAdminGroupMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(playerRoute(seed.userId()));

    assertPlayerKept(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager deletes a plain member")
  void given_playerManagerOfDefaultTenant_should_deletePlainMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(playerRoute(seed.userId()));

    assertPlayerDeleted(seed, status);
  }

  @Test
  @DisplayName("The root administrator does not delete a member of the Administrators group")
  void given_rootCaller_should_notDeleteAdminGroupMember() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(playerRoute(seed.userId()), root);

    assertPlayerKept(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A bulk delete skips a member of the Administrators group and deletes a plain one")
  void given_playerManagerOfDefaultTenant_should_bulkDeleteOnlyPlainMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed member = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);
    Seed plain = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = bulkDeleteThrough(List.of(member.userId(), plain.userId()));

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(userRows(member.userId()))
        .as("account of the member of the Administrators group (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(membershipRows(member.userId(), member.tenantId()))
        .as("membership row of the member (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(userRows(plain.userId()))
        .as("account of the plain member of the same request (the call answered %s)", status)
        .isZero();
    softly
        .assertThat(membershipRows(plain.userId(), plain.tenantId()))
        .as("membership row of the plain member")
        .isZero();
    softly.assertThat(status).as("status of the bulk delete").isBetween(200, 299);
    softly.assertAll();
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A bulk delete skips the root administrator")
  void given_playerManagerOfDefaultTenant_should_notBulkDeleteRootAdmin() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed root = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);
    Seed plain = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = bulkDeleteThrough(List.of(root.userId(), plain.userId()));

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(userRows(root.userId()))
        .as("account of the root administrator (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(userRows(plain.userId()))
        .as("account of the plain member of the same request")
        .isZero();
    softly.assertThat(status).as("status of the bulk delete").isBetween(200, 299);
    softly.assertAll();
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X does not delete a member of the Administrators group")
  void given_playerManagerOfTenantX_should_notDeleteAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.DELETE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, tenantX);

    int status = detachThrough(tenantPlayerRoute(tenantX, seed.userId()));

    assertPlayerKept(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X deletes a plain member")
  void given_playerManagerOfTenantX_should_deletePlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.DELETE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = detachThrough(tenantPlayerRoute(tenantX, seed.userId()));

    assertPlayerDeleted(seed, status);
  }

  @Test
  @DisplayName(
      "The root administrator does not delete a member of the Administrators group, on the tenant route")
  void given_rootCaller_should_notDeleteAdminGroupMemberOnTenantRoute() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(tenantPlayerRoute(DEFAULT_TENANT_UUID, seed.userId()), root);

    assertPlayerKept(seed, status);
  }

  @Test
  @DisplayName("The root administrator deletes a plain member")
  void given_rootCaller_should_deletePlainMember() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(playerRoute(seed.userId()), root);

    assertPlayerDeleted(seed, status);
  }

  @Test
  @DisplayName("The root administrator deletes a plain member, on the tenant route")
  void given_rootCaller_should_deletePlainMemberOnTenantRoute() throws Exception {
    RequestPostProcessor root = rootCaller();
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(tenantPlayerRoute(DEFAULT_TENANT_UUID, seed.userId()), root);

    assertPlayerDeleted(seed, status);
  }

  // -- PLAYER UPDATE --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not update a member of the Administrators group")
  void given_playerManagerOfDefaultTenant_should_notUpdateAdminGroupMemberThroughPlayers()
      throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = updatePlayerThrough(playerRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X does not update a member of the Administrators group")
  void given_playerManagerOfTenantX_should_notUpdateAdminGroupMemberThroughPlayers()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, tenantX);

    int status = updatePlayerThrough(tenantPlayerRoute(tenantX, seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not update the root administrator")
  void given_playerManagerOfDefaultTenant_should_notUpdateRootAdminThroughPlayers()
      throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updatePlayerThrough(playerRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager updates a plain member")
  void given_playerManagerOfDefaultTenant_should_updatePlainMemberThroughPlayers()
      throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);

    int status = updatePlayerThrough(playerRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X updates a plain member")
  void given_playerManagerOfTenantX_should_updatePlainMemberThroughPlayers() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN_MEMBER, tenantX);

    int status = updatePlayerThrough(tenantPlayerRoute(tenantX, seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group updates the root administrator")
  void given_adminGroupMemberCaller_should_updateRootAdminThroughPlayers() throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updatePlayerThrough(playerRoute(seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A member of the Administrators group updates the root administrator, on the tenant route")
  void given_adminGroupMemberCaller_should_updateRootAdminThroughPlayersOnTenantRoute()
      throws Exception {
    joinPlatformAdminGroup();
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);

    int status = updatePlayerThrough(tenantPlayerRoute(DEFAULT_TENANT_UUID, seed.userId()), seed);

    assertProfileUpdated(seed, status);
  }

  // -- A NON-MEMBER OF THE WRITE TENANT --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A detach of a user who is not a member answers the same for every user")
  void given_userDeleterOfDefaultTenant_should_answerAlikeForNonMembers() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    String plainId = userOutsideTheWriteTenant(false);
    String adminGroupId = userOutsideTheWriteTenant(true);

    int plainStatus = detachThrough(defaultRoute(plainId));
    int adminGroupStatus = detachThrough(defaultRoute(adminGroupId));

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(userRows(adminGroupId))
        .as(
            "account of the user in the Administrators group (the call answered %s)",
            adminGroupStatus)
        .isEqualTo(1);
    softly
        .assertThat(count("users_groups", "group_id", adminGroupId, PLATFORM_ADMIN_GROUP_ID))
        .as("platform group link of that user (the call answered %s)", adminGroupStatus)
        .isEqualTo(1);
    softly
        .assertThat(membershipRows(adminGroupId, DEFAULT_TENANT_UUID))
        .as("membership of that user in the write tenant (the call answered %s)", adminGroupStatus)
        .isZero();
    softly
        .assertThat(membershipRows(plainId, DEFAULT_TENANT_UUID))
        .as("membership of the plain user in the write tenant")
        .isZero();
    softly.assertThat(plainStatus).as("status for the plain user").isBetween(200, 299);
    softly
        .assertThat(adminGroupStatus)
        .as("status for the user in the Administrators group")
        .isEqualTo(plainStatus);
    softly.assertAll();
  }

  // -- A TENANT ADMINISTRATOR AGAINST A MEMBER OF THE ADMINISTRATORS GROUP --

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName(
      "An administrator of the tenant does not update a member of the Administrators group")
  void given_tenantAdminOfDefaultTenant_should_notUpdateAdminGroupMember() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = updateThrough(defaultRoute(seed.userId()), seed);

    assertProfileUnchanged(seed, status);
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName(
      "An administrator of the tenant does not detach a member of the Administrators group from it")
  void given_tenantAdminOfDefaultTenant_should_notDetachAdminGroupMember() throws Exception {
    tenantIsolationHelper.grantCapabilitiesInTenant(DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);

    int status = detachThrough(defaultRoute(seed.userId()));

    assertStillAttached(seed, status);
  }

  // -- ASSERTIONS --

  /** The write must leave the profile, the tags and the organization of the target as they were. */
  private void assertProfileUnchanged(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the target (the call answered %s)", status)
        .isEqualTo(BEFORE_PGP);
    softly
        .assertThat(column(seed.userId(), "user_phone"))
        .as("phone of the target (the call answered %s)", status)
        .isEqualTo(BEFORE_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_phone2"))
        .as("second phone of the target (the call answered %s)", status)
        .isEqualTo(BEFORE_PHONE2);
    softly
        .assertThat(column(seed.userId(), "user_firstname"))
        .as("firstname of the target (the call answered %s)", status)
        .isEqualTo(BEFORE_FIRSTNAME);
    softly
        .assertThat(count("users_tags", "tag_id", seed.userId(), seed.tagId()))
        .as("tag link of the target in the write tenant (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(
            count("users_organizations", "organization_id", seed.userId(), seed.organizationId()))
        .as("organization link of the target in the write tenant (the call answered %s)", status)
        .isEqualTo(1);
    softly.assertThat(status).as("status of the refused update").isEqualTo(403);
    softly.assertAll();
  }

  /** The control: the same query sees every change on a member who is not an administrator. */
  private void assertProfileUpdated(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the update").isBetween(200, 299);
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the member")
        .isEqualTo(AFTER_PGP);
    softly
        .assertThat(column(seed.userId(), "user_phone"))
        .as("phone of the member")
        .isEqualTo(AFTER_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_phone2"))
        .as("second phone of the member")
        .isEqualTo(AFTER_PHONE2);
    softly
        .assertThat(column(seed.userId(), "user_firstname"))
        .as("firstname of the member")
        .isEqualTo(AFTER_FIRSTNAME);
    softly
        .assertThat(count("users_tags", "tag_id", seed.userId(), seed.tagId()))
        .as("tag link of the member in the write tenant")
        .isZero();
    softly
        .assertThat(
            count("users_organizations", "organization_id", seed.userId(), seed.organizationId()))
        .as("organization link of the member in the write tenant")
        .isZero();
    softly.assertAll();
  }

  /** The detach must leave the membership and the groups the tenant granted to the target. */
  private void assertStillAttached(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the target in the write tenant (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(count("users_groups", "group_id", seed.userId(), seed.groupId()))
        .as("tenant-granted group link of the target (the call answered %s)", status)
        .isEqualTo(1);
    softly.assertThat(status).as("status of the refused detach").isEqualTo(403);
    softly.assertAll();
  }

  /** The control: the same queries see the membership and the groups go on a plain member. */
  private void assertDetached(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the detach").isBetween(200, 299);
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the member in the write tenant")
        .isZero();
    softly
        .assertThat(groupRowsInTenant(seed.userId(), seed.tenantId()))
        .as("tenant-granted groups of the member")
        .isZero();
    softly.assertAll();
  }

  /** The player stays: its account, its membership and the groups the tenant granted to it. */
  private void assertPlayerKept(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(userRows(seed.userId()))
        .as("account of the player (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the player (the call answered %s)", status)
        .isEqualTo(1);
    softly
        .assertThat(count("users_groups", "group_id", seed.userId(), seed.groupId()))
        .as("tenant-granted group link of the player (the call answered %s)", status)
        .isEqualTo(1);
    softly.assertThat(status).as("status of the refused delete").isEqualTo(403);
    softly.assertAll();
  }

  /** The control: the same queries see the account and the membership go for a plain member. */
  private void assertPlayerDeleted(Seed seed, int status) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(status).as("status of the delete").isBetween(200, 299);
    softly.assertThat(userRows(seed.userId())).as("account of the member").isZero();
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the member")
        .isZero();
    softly.assertAll();
  }

  /**
   * Makes the annotated caller a member of the platform Administrators group, flag not set. The
   * caller also holds the tenant user capability its test names: the access check of the route
   * reads that capability, and a platform group alone does not satisfy it.
   */
  private void joinPlatformAdminGroup() {
    String callerId = testUserHolder.get().getId();
    jdbc.update(
        "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        callerId,
        PLATFORM_ADMIN_GROUP_ID);
    platformGroupCallers.add(callerId);
    assertThat(links("users_groups", "group_id", callerId))
        .as("the caller holds the platform Administrators group")
        .contains(PLATFORM_ADMIN_GROUP_ID);
  }

  /** A user who belongs to no tenant, in the platform Administrators group or not. */
  private String userOutsideTheWriteTenant(boolean inAdminGroup) {
    String userId = userRepository.save(UserFixture.getUserWithDefaultEmail()).getId();
    seededUsers.add(userId);
    if (inAdminGroup) {
      jdbc.update(
          "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          userId,
          PLATFORM_ADMIN_GROUP_ID);
    }
    assertThat(membershipRows(userId, DEFAULT_TENANT_UUID))
        .as("the user is not in the write tenant")
        .isZero();
    return userId;
  }

  /** The root user as the caller: its flag is set and it belongs to the default tenant. */
  private RequestPostProcessor rootCaller() {
    User root = userRepository.findById(ADMIN_UUID).orElseThrow();
    assertThat(root.isAdmin()).as("the root user has the admin flag").isTrue();
    assertThat(membershipRows(ADMIN_UUID, DEFAULT_TENANT_UUID))
        .as("the root user is in the default tenant")
        .isEqualTo(1);
    return authentication(UserService.buildAuthenticationToken(root));
  }

  private void assertCallerMemberships(Set<String> expected) {
    String callerId = testUserHolder.get().getId();
    assertThat(links("users_tenants", "tenant_id", callerId))
        .as("tenants of the caller")
        .containsExactlyInAnyOrderElementsOf(expected);
    assertThat(
            jdbc.queryForObject(
                "SELECT user_admin FROM users WHERE user_id = ?", Boolean.class, callerId))
        .as("the caller is not a platform administrator")
        .isFalse();
  }

  // -- CALLS --

  private String defaultRoute(String userId) {
    return TenantUserApi.USER_URI + "/" + userId;
  }

  private String tenantRoute(String tenantId, String userId) {
    return TenantUserApi.TENANT_USER_URI.replace("{tenantId}", tenantId) + "/" + userId;
  }

  private String playerRoute(String userId) {
    return PlayerApi.PLAYER_URI + "/" + userId;
  }

  private String tenantPlayerRoute(String tenantId, String userId) {
    return PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", tenantId) + "/" + userId;
  }

  /** The caller is the user the test annotation sets up. */
  private int updateThrough(String uri, Seed seed) throws Exception {
    return updateThrough(uri, seed, null);
  }

  /**
   * Answers the status of the call. The rows are what each case asserts first, the status comes
   * last.
   *
   * @param caller the authentication of the caller, or null for the annotated mock user
   */
  private int updateThrough(String uri, Seed seed, RequestPostProcessor caller) throws Exception {
    UserInput input =
        new UserInput(
            column(seed.userId(), "user_email"),
            AFTER_FIRSTNAME,
            column(seed.userId(), "user_lastname"),
            null,
            AFTER_PGP,
            AFTER_PHONE,
            AFTER_PHONE2,
            null,
            List.of(),
            Boolean.TRUE.equals(
                jdbc.queryForObject(
                    "SELECT user_admin FROM users WHERE user_id = ?",
                    Boolean.class,
                    seed.userId())),
            List.of());
    MockHttpServletRequestBuilder request =
        put(uri)
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf());
    return mvc.perform(caller == null ? request : request.with(caller))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  /** The same write through the players route: the same fields, the player input. */
  private int updatePlayerThrough(String uri, Seed seed) throws Exception {
    PlayerInput input = new PlayerInput();
    input.setEmail(column(seed.userId(), "user_email"));
    input.setFirstname(AFTER_FIRSTNAME);
    input.setLastname(column(seed.userId(), "user_lastname"));
    input.setPgpKey(AFTER_PGP);
    input.setPhone(AFTER_PHONE);
    input.setPhone2(AFTER_PHONE2);
    return mvc.perform(
            put(uri)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int detachThrough(String uri) throws Exception {
    return detachThrough(uri, null);
  }

  private int detachThrough(String uri, RequestPostProcessor caller) throws Exception {
    MockHttpServletRequestBuilder request =
        delete(uri).accept(MediaType.APPLICATION_JSON).with(csrf());
    return mvc.perform(caller == null ? request : request.with(caller))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int bulkDeleteThrough(List<String> userIds) throws Exception {
    PlayerBulkProcessingInput input = new PlayerBulkProcessingInput();
    input.setUserIdsToProcess(userIds);
    return mvc.perform(
            delete(PlayerApi.PLAYER_URI)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  // -- FIXTURES --

  /** A tenant the caller manages with the capability, as its only tenant. */
  private String tenantWithCallerAs(Capability capability) throws Exception {
    String tenantId =
        tenantIsolationHelper.createTenantWithCapabilities("Tenant X", Set.of(capability)).getId();
    createdTenants.add(tenantId);
    return tenantId;
  }

  /**
   * Makes the target a member of the write tenant, holding a known profile, one tag, one
   * organization and one group of that tenant.
   */
  private Seed seed(Target target, String tenantId) {
    String userId =
        target == Target.ROOT_ADMIN
            ? ADMIN_UUID
            : userRepository.save(UserFixture.getUserWithDefaultEmail()).getId();
    if (target != Target.ROOT_ADMIN) {
      seededUsers.add(userId);
    }
    jdbc.update(
        "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        userId,
        tenantId);
    if (target == Target.ADMIN_GROUP_MEMBER) {
      jdbc.update(
          "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          userId,
          PLATFORM_ADMIN_GROUP_ID);
      if (DEFAULT_TENANT_UUID.equals(tenantId)) {
        jdbc.update(
            "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
            userId,
            DEFAULT_ADMIN_GROUP_ID);
      }
    }
    jdbc.update(
        "UPDATE users SET user_pgp_key = ?, user_phone = ?, user_phone2 = ?, user_firstname = ?"
            + " WHERE user_id = ?",
        BEFORE_PGP,
        BEFORE_PHONE,
        BEFORE_PHONE2,
        BEFORE_FIRSTNAME,
        userId);

    String tagId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tags (tag_id, tag_name, tag_color, tag_created_at, tag_updated_at, tenant_id)"
            + " VALUES (?, ?, '#123456', now(), now(), ?)",
        tagId,
        "tag-" + tagId,
        tenantId);
    seededTags.add(tagId);
    jdbc.update("INSERT INTO users_tags (user_id, tag_id) VALUES (?, ?)", userId, tagId);

    String organizationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO organizations (organization_id, organization_name, organization_created_at,"
            + " organization_updated_at, tenant_id) VALUES (?, ?, now(), now(), ?)",
        organizationId,
        "organization-" + organizationId,
        tenantId);
    seededOrganizations.add(organizationId);
    jdbc.update(
        "INSERT INTO users_organizations (user_id, organization_id) VALUES (?, ?)",
        userId,
        organizationId);

    String groupId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO groups (group_id, group_name, group_description, group_default_user_assign,"
            + " tenant_id) VALUES (?, ?, 'group of the tenant', false, ?)",
        groupId,
        "group-" + groupId,
        tenantId);
    seededGroups.add(groupId);
    jdbc.update("INSERT INTO users_groups (user_id, group_id) VALUES (?, ?)", userId, groupId);

    tenantMembershipCacheManager.evict(userId, tenantId);
    assertThat(membershipRows(userId, tenantId))
        .as("the target is in the write tenant")
        .isEqualTo(1);
    return new Seed(userId, tenantId, tagId, organizationId, groupId);
  }

  // -- SQL, unscoped --

  private String column(String userId, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM users WHERE user_id = ?", String.class, userId);
  }

  private int userRows(String userId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM users WHERE user_id = ?", Integer.class, userId);
  }

  private int membershipRows(String userId, String tenantId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM users_tenants WHERE user_id = ? AND tenant_id = ?",
        Integer.class,
        userId,
        tenantId);
  }

  private int groupRowsInTenant(String userId, String tenantId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM users_groups ug JOIN groups g ON g.group_id = ug.group_id"
            + " WHERE ug.user_id = ? AND g.tenant_id = ?",
        Integer.class,
        userId,
        tenantId);
  }

  private int count(String table, String column, String userId, String id) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE user_id = ? AND " + column + " = ?",
        Integer.class,
        userId,
        id);
  }

  private List<String> links(String table, String column, String userId) {
    return jdbc.queryForList(
        "SELECT " + column + " FROM " + table + " WHERE user_id = ?", String.class, userId);
  }

  private void putBack(String table, String column, String userId, List<String> rows) {
    jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", userId);
    for (String row : rows) {
      jdbc.update("INSERT INTO " + table + " (user_id, " + column + ") VALUES (?, ?)", userId, row);
    }
  }
}

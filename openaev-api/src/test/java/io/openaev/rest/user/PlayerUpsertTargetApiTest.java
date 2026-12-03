package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.database.model.User.ADMIN_UUID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.service.UserService;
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
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The player upsert writes the profile of a user who is a member of the write tenant and is not a
 * platform administrator, and attaches nobody else to the write tenant. Two kinds of administrator
 * are covered: the root user (its flag is set) and a member of the platform Administrators group
 * (its flag is not set). A user who is a member of another tenant only is the third kind of target.
 * A plain member of the write tenant and a new e-mail are the controls of every route.
 *
 * <p>Each case runs through the real route, on both the non-prefixed and the tenant-prefixed path,
 * with the real access check of the player create capability. The effect is read by SQL on the
 * rows, never from the status.
 *
 * <p>Not {@code @Transactional}: a refused write answers a non-2xx status, and the rule depends on
 * the transaction boundary of the request. The rows a test writes for its targets and for the root
 * user are restored or deleted in {@link #restore}. The callers and their groups, which the test
 * annotation creates, go with the database restore of the test class.
 */
@DisplayName("Player upsert on an existing user")
public class PlayerUpsertTargetApiTest extends IntegrationTest {

  private static final String BEFORE_PGP = "before-key";
  private static final String BEFORE_PHONE = "+33100000000";
  private static final String BEFORE_PHONE2 = "+33100000001";
  private static final String BEFORE_FIRSTNAME = "BeforeFirstname";
  private static final String AFTER_PGP = "after-key";
  private static final String AFTER_PHONE = "+33200000000";
  private static final String AFTER_FIRSTNAME = "AfterFirstname";

  /** The one message of the refusal of an e-mail that names an account the caller may not write. */
  private static final String ACCOUNT_NOT_ADDABLE =
      "This account can only be added to this tenant or changed by a platform administrator.";

  private static final String PLATFORM_ADMIN_GROUP_ID =
      AdminPrivilegeService.PLATFORM_ADMIN_ACCESS.groupId();

  private enum Target {
    ROOT_ADMIN,
    ADMIN_GROUP_MEMBER,
    PLAIN
  }

  private enum Membership {
    /** A member of the write tenant. */
    WRITE_TENANT,
    /** A member of the default tenant only, the write tenant being another one. */
    OTHER_TENANT
  }

  /** What the target holds before the call. */
  private record Seed(String userId, String tenantId, boolean memberOfWriteTenant) {}

  /** The answer of a call. */
  private record Answer(int status, String body, String reason) {}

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
  private final List<String> groupCallers = new ArrayList<>();
  private final List<String> createdTenants = new ArrayList<>();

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
   * Every block runs, whatever an earlier one did: a failing cleanup must leave the root user as
   * the next test needs it. The first failure is rethrown at the end.
   */
  @AfterEach
  void restore() {
    List<Throwable> failures = new ArrayList<>();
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
    for (String callerId : groupCallers) {
      attempt(
          failures,
          () ->
              jdbc.update(
                  "DELETE FROM users_groups WHERE user_id = ? AND group_id = ?",
                  callerId,
                  PLATFORM_ADMIN_GROUP_ID));
    }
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
    attempt(failures, () -> tenantMembershipCacheManager.evict(ADMIN_UUID, DEFAULT_TENANT_UUID));
    attempt(
        failures,
        () -> tenantIsolationHelper.deleteCommittedTenants(createdTenants.toArray(String[]::new)));
    seededUsers.clear();
    groupCallers.clear();
    createdTenants.clear();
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

  // -- WRITE TENANT = THE DEFAULT TENANT, the caller's only tenant --

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not upsert the root administrator")
  void given_playerManagerOfDefaultTenant_should_notUpsertRootAdmin() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not upsert the root administrator, on the tenant route")
  void given_playerManagerOfDefaultTenant_should_notUpsertRootAdminOnTenantRoute()
      throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ROOT_ADMIN, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager does not upsert a member of the Administrators group")
  void given_playerManagerOfDefaultTenant_should_notUpsertAdminGroupMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A player manager does not upsert a member of the Administrators group, on the tenant route")
  void given_playerManagerOfDefaultTenant_should_notUpsertAdminGroupMemberOnTenantRoute()
      throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager upserts a plain member")
  void given_playerManagerOfDefaultTenant_should_upsertPlainMember() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager upserts a plain member, on the tenant route")
  void given_playerManagerOfDefaultTenant_should_upsertPlainMemberOnTenantRoute() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

    Answer answer = upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager upserts a new e-mail")
  void given_playerManagerOfDefaultTenant_should_createNewPlayer() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));

    String email = newEmail();
    Answer answer = upsertThrough(defaultRoute(), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, DEFAULT_TENANT_UUID, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A player manager upserts a new e-mail, on the tenant route")
  void given_playerManagerOfDefaultTenant_should_createNewPlayerOnTenantRoute() throws Exception {
    assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));

    String email = newEmail();
    Answer answer =
        upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, DEFAULT_TENANT_UUID, answer);
  }

  // -- WRITE TENANT = TENANT X, the caller's only tenant; other users belong to the default tenant
  // --

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X does not upsert a user of another tenant")
  void given_playerManagerOfTenantX_should_notUpsertPlainUserOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not upsert a user of another tenant, on the tenant route")
  void given_playerManagerOfTenantX_should_notUpsertPlainUserOfOtherTenantOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not upsert a member of the Administrators group who"
          + " belongs to another tenant")
  void given_playerManagerOfTenantX_should_notUpsertAdminGroupMemberOfOtherTenant()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not upsert a member of the Administrators group who"
          + " belongs to another tenant, on the tenant route")
  void given_playerManagerOfTenantX_should_notUpsertAdminGroupMemberOfOtherTenantOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X does not upsert the root administrator")
  void given_playerManagerOfTenantX_should_notUpsertRootAdminOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not upsert the root administrator, on the tenant route")
  void given_playerManagerOfTenantX_should_notUpsertRootAdminOfOtherTenantOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not upsert a member of the Administrators group who is a"
          + " member of tenant X")
  void given_playerManagerOfTenantX_should_notUpsertAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), changeOf(seed));

    assertProfileUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not read the profile of a user of another tenant when the"
          + " body changes nothing")
  void given_playerManagerOfTenantX_should_notReadProfileOfUserOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);
    assertThat(column(seed.userId(), "user_pgp_key"))
        .as("the row of the other tenant's user holds the key before the call")
        .isEqualTo(BEFORE_PGP);

    Answer answer = upsertThrough(tenantRoute(tenantX), sameAsStored(seed));

    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(membershipRows(seed.userId(), tenantX))
        .as(
            "membership row of the user in the write tenant (the call answered %s)",
            answer.status())
        .isZero();
    softly.assertThat(answer.status()).as("status of the refused call").isEqualTo(403);
    softly.assertThat(answer.reason()).as("message of the refusal").isEqualTo(ACCOUNT_NOT_ADDABLE);
    softly.assertAll();
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X reads the profile of a member of tenant X")
  void given_playerManagerOfTenantX_should_readProfileOfPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), sameAsStored(seed));

    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
    softly
        .assertThat(answer.body())
        .as("body of the call for a member of the write tenant")
        .contains(BEFORE_PGP)
        .contains(BEFORE_PHONE);
    softly.assertAll();
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X upserts a plain member of tenant X")
  void given_playerManagerOfTenantX_should_upsertPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X upserts a plain member of tenant X, on the tenant route")
  void given_playerManagerOfTenantX_should_upsertPlainMemberOnTenantRoute() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X upserts a new e-mail")
  void given_playerManagerOfTenantX_should_createNewPlayer() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer = upsertThrough(defaultRoute(), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, tenantX, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X upserts a new e-mail, on the tenant route")
  void given_playerManagerOfTenantX_should_createNewPlayerOnTenantRoute() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer = upsertThrough(tenantRoute(tenantX), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, tenantX, answer);
  }

  // -- CREATE BY E-MAIL, an e-mail that already belongs to an account --

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X does not create a player for a user of another tenant")
  void given_playerManagerOfTenantX_should_notCreateByEmailForUserOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(createRoute(), createOf(seed));

    assertNotAttachedNorRead(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not create a player for a user of another tenant, on the"
          + " tenant route")
  void given_playerManagerOfTenantX_should_notCreateByEmailForUserOfOtherTenantOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(createTenantRoute(tenantX), createOf(seed));

    assertNotAttachedNorRead(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not create a player for a member of the Administrators"
          + " group who belongs to another tenant")
  void given_playerManagerOfTenantX_should_notCreateByEmailForAdminGroupMemberOfOtherTenant()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(createTenantRoute(tenantX), createOf(seed));

    assertNotAttachedNorRead(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not create a player for a member of the Administrators"
          + " group who is a member of tenant X")
  void given_playerManagerOfTenantX_should_notCreateByEmailForAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(createTenantRoute(tenantX), createOf(seed));

    assertNotAttachedNorRead(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X creates a player for a plain member of tenant X")
  void given_playerManagerOfTenantX_should_createByEmailForPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(createTenantRoute(tenantX), createOf(seed));

    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
    softly
        .assertThat(answer.body())
        .as("body of the create for a member of the write tenant")
        .contains(BEFORE_PGP);
    softly
        .assertThat(membershipRows(seed.userId(), tenantX))
        .as("membership row of the member in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  @Test
  @WithMockUser
  @DisplayName("A player manager of tenant X creates a player for a new e-mail")
  void given_playerManagerOfTenantX_should_createByEmailForNewEmail() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer = upsertThrough(createRoute(), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, tenantX, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X creates a player for a new e-mail, on the tenant route")
  void given_playerManagerOfTenantX_should_createByEmailForNewEmailOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer =
        upsertThrough(createTenantRoute(tenantX), input(email, AFTER_FIRSTNAME, AFTER_PGP));

    assertPlayerCreated(email, tenantX, answer);
  }

  // -- THE CALLER IS A PLATFORM ADMINISTRATOR: equals among themselves, may attach a user of
  // another tenant --

  @Test
  @WithMockUser
  @DisplayName("The root administrator upserts a user who belongs to another tenant")
  void given_rootAdministrator_should_upsertUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    var caller = callerRoot();

    Answer answer = upsertAs(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed), caller);

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("The root administrator upserts a member of the Administrators group")
  void given_rootAdministrator_should_upsertAdminGroupMember() throws Exception {
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);
    var caller = callerRoot();

    Answer answer = upsertAs(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed), caller);

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group upserts a user who belongs to another tenant")
  void given_adminGroupMember_should_upsertUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    callerJoinsTheAdministratorsGroup();

    Answer answer = upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group upserts another member of the group")
  void given_adminGroupMember_should_upsertAdminGroupMember() throws Exception {
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);
    callerJoinsTheAdministratorsGroup();

    Answer answer = upsertThrough(tenantRoute(DEFAULT_TENANT_UUID), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group creates a player for a user of another tenant")
  void given_adminGroupMember_should_createByEmailForUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    callerJoinsTheAdministratorsGroup();

    Answer answer = upsertThrough(createTenantRoute(DEFAULT_TENANT_UUID), createOf(seed));

    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
    softly
        .assertThat(membershipRows(seed.userId(), DEFAULT_TENANT_UUID))
        .as("membership row of the user in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  // -- NO-OP BRANCH of the upsert: a body that changes nothing --

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not read the profile of a member of the Administrators"
          + " group who is a member of tenant X when the body changes nothing")
  void given_playerManagerOfTenantX_should_notReadProfileOfAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(tenantRoute(tenantX), sameAsStored(seed));

    assertNotReadAndUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X does not read the profile of a user of another tenant when the"
          + " body changes nothing, on the non-prefixed route")
  void given_playerManagerOfTenantX_should_notReadProfileOfUserOfOtherTenantOnDefaultRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), sameAsStored(seed));

    assertNotReadAndUnchanged(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A player manager of tenant X reads the profile of a member of tenant X when the body"
          + " changes nothing, on the non-prefixed route")
  void given_playerManagerOfTenantX_should_readProfileOfPlainMemberOnDefaultRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TEAMS_AND_PLAYERS);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = upsertThrough(defaultRoute(), sameAsStored(seed));

    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
    softly
        .assertThat(answer.body())
        .as("body of the call for a member of the write tenant")
        .contains(BEFORE_PGP)
        .contains(BEFORE_PHONE);
    softly.assertAll();
  }

  // -- USERS ROUTE, create or attach by e-mail --

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X does not attach a user of another tenant")
  void given_userManagerOfTenantX_should_notAttachUserOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = usersThrough(usersRoute(), userInputOf(seed));

    assertNotAttachedNorAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X does not attach a user of another tenant, on the tenant route")
  void given_userManagerOfTenantX_should_notAttachUserOfOtherTenantOnTenantRoute()
      throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = usersThrough(usersTenantRoute(tenantX), userInputOf(seed));

    assertNotAttachedNorAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X does not attach a member of the Administrators group who"
          + " belongs to another tenant")
  void given_userManagerOfTenantX_should_notAttachAdminGroupMemberOfOtherTenant() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.OTHER_TENANT, tenantX);

    Answer answer = usersThrough(usersRoute(), userInputOf(seed));

    assertNotAttachedNorAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X does not attach a member of the Administrators group who is a"
          + " member of tenant X")
  void given_userManagerOfTenantX_should_notAttachAdminGroupMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

    Answer answer = usersThrough(usersTenantRoute(tenantX), userInputOf(seed));

    assertNotAttachedNorAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X does not attach the root administrator")
  void given_userManagerOfTenantX_should_notAttachRootAdmin() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.ROOT_ADMIN, Membership.OTHER_TENANT, tenantX);

    Answer answer = usersThrough(usersTenantRoute(tenantX), userInputOf(seed));

    assertNotAttachedNorAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X attaches a plain member of tenant X")
  void given_userManagerOfTenantX_should_attachPlainMember() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = usersThrough(usersRoute(), userInputOf(seed));

    assertAttachedAndAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName(
      "A user manager of tenant X attaches a plain member of tenant X, on the tenant route")
  void given_userManagerOfTenantX_should_attachPlainMemberOnTenantRoute() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));
    Seed seed = seed(Target.PLAIN, Membership.WRITE_TENANT, tenantX);

    Answer answer = usersThrough(usersTenantRoute(tenantX), userInputOf(seed));

    assertAttachedAndAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X creates a user for a new e-mail")
  void given_userManagerOfTenantX_should_createUserForNewEmail() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer = usersThrough(usersRoute(), userInput(email));

    assertUserCreated(email, tenantX, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("A user manager of tenant X creates a user for a new e-mail, on the tenant route")
  void given_userManagerOfTenantX_should_createUserForNewEmailOnTenantRoute() throws Exception {
    String tenantX = tenantWithCallerAs(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
    assertCallerMemberships(Set.of(tenantX));

    String email = newEmail();
    Answer answer = usersThrough(usersTenantRoute(tenantX), userInput(email));

    assertUserCreated(email, tenantX, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName("A member of the Administrators group attaches a user of another tenant")
  void given_adminGroupMember_should_attachUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    callerJoinsTheAdministratorsGroup();

    Answer answer = usersThrough(usersTenantRoute(DEFAULT_TENANT_UUID), userInputOf(seed));

    assertAttachedAndAnswered(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A member of the Administrators group attaches a user of another tenant, on the non-prefixed"
          + " route")
  void given_adminGroupMember_should_attachUserOfOtherTenantOnDefaultRoute() throws Exception {
    String secondTenant = secondTenant();
    // The non-prefixed route takes every tenant of the caller: leave it in the default one only.
    tenantIsolationHelper.detachCurrentUserFromTenant(secondTenant);
    Seed seed = seedOfSecondTenant(secondTenant);
    callerJoinsTheAdministratorsGroup();

    Answer answer = usersThrough(usersRoute(), userInputOf(seed));

    assertAttachedAndAnswered(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("The root administrator attaches a user of another tenant")
  void given_rootAdministrator_should_attachUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    var caller = callerRoot();

    Answer answer = usersAs(usersTenantRoute(DEFAULT_TENANT_UUID), userInputOf(seed), caller);

    assertAttachedAndAnswered(seed, answer);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "A member of the Administrators group upserts a user who belongs to another tenant, on the"
          + " non-prefixed route")
  void given_adminGroupMember_should_upsertUserOfOtherTenantOnDefaultRoute() throws Exception {
    String secondTenant = secondTenant();
    // The non-prefixed route takes every tenant of the caller: leave it in the default one only.
    tenantIsolationHelper.detachCurrentUserFromTenant(secondTenant);
    Seed seed = seedOfSecondTenant(secondTenant);
    callerJoinsTheAdministratorsGroup();

    Answer answer = upsertThrough(defaultRoute(), changeOf(seed));

    assertProfileUpdated(seed, answer);
  }

  @Test
  @WithMockUser
  @DisplayName("The root administrator creates a player for a user who belongs to another tenant")
  void given_rootAdministrator_should_createByEmailForUserOfOtherTenant() throws Exception {
    String secondTenant = secondTenant();
    Seed seed = seedOfSecondTenant(secondTenant);
    var caller = callerRoot();

    Answer answer = upsertAs(createTenantRoute(DEFAULT_TENANT_UUID), createOf(seed), caller);

    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
    softly
        .assertThat(membershipRows(seed.userId(), DEFAULT_TENANT_UUID))
        .as("membership row of the user in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  // -- ASSERTIONS --

  /**
   * The upsert must leave the profile of the target as it is before the call, and add no membership
   * to the write tenant. An omitted field of the body (the second phone) is part of the profile.
   */
  private void assertProfileUnchanged(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly
        .assertThat(column(seed.userId(), "user_phone"))
        .as("phone of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_phone2"))
        .as("second phone of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PHONE2);
    softly
        .assertThat(column(seed.userId(), "user_firstname"))
        .as("firstname of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_FIRSTNAME);
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as(
            "membership row of the target in the write tenant (the call answered %s)",
            answer.status())
        .isEqualTo(seed.memberOfWriteTenant() ? 1 : 0);
    softly.assertThat(answer.status()).as("status of the refused upsert").isEqualTo(403);
    softly.assertThat(answer.reason()).as("message of the refusal").isEqualTo(ACCOUNT_NOT_ADDABLE);
    softly.assertAll();
  }

  /** The control: the same queries see every change on a member who is not an administrator. */
  private void assertProfileUpdated(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the upsert").isBetween(200, 299);
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the member")
        .isEqualTo(AFTER_PGP);
    softly
        .assertThat(column(seed.userId(), "user_phone"))
        .as("phone of the member")
        .isEqualTo(AFTER_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_firstname"))
        .as("firstname of the member")
        .isEqualTo(AFTER_FIRSTNAME);
    softly
        .assertThat(column(seed.userId(), "user_phone2"))
        .as("second phone of the member, omitted from the body")
        .isNull();
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the member in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  /** The control: a new e-mail makes a player of the write tenant. */
  private void assertPlayerCreated(String email, String tenantId, Answer answer) {
    String userId =
        jdbc.queryForObject("SELECT user_id FROM users WHERE user_email = ?", String.class, email);
    seededUsers.add(userId);
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the upsert").isBetween(200, 299);
    softly
        .assertThat(column(userId, "user_pgp_key"))
        .as("pgp key of the new player")
        .isEqualTo(AFTER_PGP);
    softly
        .assertThat(membershipRows(userId, tenantId))
        .as("membership row of the new player in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  /**
   * A create by e-mail writes no profile: the rule is that nobody is attached to the write tenant
   * and the answer carries no profile.
   */
  private void assertNotAttachedNorRead(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as(
            "membership row of the user in the write tenant (the call answered %s)",
            answer.status())
        .isEqualTo(seed.memberOfWriteTenant() ? 1 : 0);
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the user (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly.assertThat(answer.status()).as("status of the refused create").isEqualTo(403);
    softly.assertThat(answer.reason()).as("message of the refusal").isEqualTo(ACCOUNT_NOT_ADDABLE);
    softly.assertAll();
  }

  /**
   * A create or attach through the users route: nobody is attached to the write tenant, the answer
   * does not carry the account, and nothing of the profile changes.
   */
  private void assertNotAttachedNorAnswered(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as(
            "membership row of the account in the write tenant (the call answered %s)",
            answer.status())
        .isEqualTo(seed.memberOfWriteTenant() ? 1 : 0);
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(seed.userId())
        .doesNotContain(BEFORE_FIRSTNAME)
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(column(seed.userId(), "user_pgp_key"))
        .as("pgp key of the account (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly.assertThat(answer.status()).as("status of the refused call").isEqualTo(403);
    softly.assertThat(answer.reason()).as("message of the refusal").isEqualTo(ACCOUNT_NOT_ADDABLE);
    softly.assertAll();
  }

  /** The control: an account that may be attached answers its own output, and is a member. */
  private void assertAttachedAndAnswered(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as("membership row of the account in the write tenant")
        .isEqualTo(1);
    softly
        .assertThat(answer.body())
        .as("body of the call for an account that may be attached")
        .contains(seed.userId())
        .contains(BEFORE_FIRSTNAME);
    softly.assertAll();
  }

  /** The control: a new e-mail makes a user who is a member of the write tenant. */
  private void assertUserCreated(String email, String tenantId, Answer answer) {
    String userId =
        jdbc.queryForObject("SELECT user_id FROM users WHERE user_email = ?", String.class, email);
    seededUsers.add(userId);
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
    softly
        .assertThat(membershipRows(userId, tenantId))
        .as("membership row of the new user in the write tenant")
        .isEqualTo(1);
    softly.assertAll();
  }

  /** A body that changes nothing is answered with no profile: the call is refused all the same. */
  private void assertNotReadAndUnchanged(Seed seed, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(membershipRows(seed.userId(), seed.tenantId()))
        .as(
            "membership row of the user in the write tenant (the call answered %s)",
            answer.status())
        .isEqualTo(seed.memberOfWriteTenant() ? 1 : 0);
    softly.assertThat(answer.status()).as("status of the refused call").isEqualTo(403);
    softly.assertThat(answer.reason()).as("message of the refusal").isEqualTo(ACCOUNT_NOT_ADDABLE);
    softly.assertAll();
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
    assertThat(links("users_groups", "group_id", callerId))
        .as("the caller is in no platform group")
        .doesNotContain(PLATFORM_ADMIN_GROUP_ID);
  }

  // -- CALLS --

  private String defaultRoute() {
    return PlayerApi.PLAYER_URI + "/upsert";
  }

  private String tenantRoute(String tenantId) {
    return PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", tenantId) + "/upsert";
  }

  private String createRoute() {
    return PlayerApi.PLAYER_URI;
  }

  private String createTenantRoute(String tenantId) {
    return PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", tenantId);
  }

  private String usersRoute() {
    return TenantUserApi.USER_URI;
  }

  private String usersTenantRoute(String tenantId) {
    return TenantUserApi.TENANT_USER_URI.replace("{tenantId}", tenantId);
  }

  /** A body for the users route, naming the account the seed describes. */
  private UserInput userInputOf(Seed seed) {
    return userInput(column(seed.userId(), "user_email"));
  }

  private UserInput userInput(String email) {
    return new UserInput(
        email,
        AFTER_FIRSTNAME,
        "AfterLastname",
        null,
        null,
        null,
        null,
        null,
        List.of(),
        false,
        List.of());
  }

  /** A body for the create by e-mail of the user the seed describes. */
  private PlayerInput createOf(Seed seed) {
    return input(column(seed.userId(), "user_email"), AFTER_FIRSTNAME, AFTER_PGP);
  }

  private String newEmail() {
    return "upsert-new-%s@unittests.invalid".formatted(UUID.randomUUID());
  }

  /** A body that changes the pgp key, the phone and the firstname, and omits the second phone. */
  private PlayerInput changeOf(Seed seed) {
    PlayerInput input = input(column(seed.userId(), "user_email"), AFTER_FIRSTNAME, AFTER_PGP);
    input.setLastname(column(seed.userId(), "user_lastname"));
    return input;
  }

  private PlayerInput input(String email, String firstname, String pgpKey) {
    PlayerInput input = new PlayerInput();
    input.setEmail(email);
    input.setFirstname(firstname);
    input.setLastname("AfterLastname");
    input.setPgpKey(pgpKey);
    input.setPhone(AFTER_PHONE);
    input.setTagIds(List.of());
    input.setTeamIds(List.of());
    return input;
  }

  /** A body holding exactly what the user stores: the upsert has nothing to write. */
  private PlayerInput sameAsStored(Seed seed) {
    PlayerInput input = new PlayerInput();
    input.setEmail(column(seed.userId(), "user_email"));
    input.setFirstname(column(seed.userId(), "user_firstname"));
    input.setLastname(column(seed.userId(), "user_lastname"));
    input.setCountry(column(seed.userId(), "user_country"));
    input.setPhone(column(seed.userId(), "user_phone"));
    input.setPhone2(column(seed.userId(), "user_phone2"));
    input.setPgpKey(column(seed.userId(), "user_pgp_key"));
    input.setTagIds(List.of());
    input.setTeamIds(List.of());
    return input;
  }

  /** The caller is the user the test annotation sets up. */
  private Answer upsertThrough(String uri, PlayerInput input) throws Exception {
    return send(post(uri), input);
  }

  /** The caller is the one given, with the credential the application builds for it. */
  private Answer upsertAs(String uri, PlayerInput input, Authentication caller) throws Exception {
    return send(post(uri).with(authentication(caller)), input);
  }

  private Answer send(MockHttpServletRequestBuilder request, Object input) throws Exception {
    var result =
        mvc.perform(
                request
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn();
    var response = result.getResponse();
    Exception resolved = result.getResolvedException();
    return new Answer(
        response.getStatus(),
        response.getContentAsString(),
        resolved == null ? null : resolved.getMessage());
  }

  /** The users route: the caller is the user the test annotation sets up. */
  private Answer usersThrough(String uri, UserInput input) throws Exception {
    return send(post(uri), input);
  }

  /** The users route: the caller is the one given. */
  private Answer usersAs(String uri, UserInput input, Authentication caller) throws Exception {
    return send(post(uri).with(authentication(caller)), input);
  }

  /** The root user, whose admin flag is set. */
  private Authentication callerRoot() {
    User root = userRepository.findById(ADMIN_UUID).orElseThrow();
    assertThat(root.isAdmin()).as("the root user holds the admin flag").isTrue();
    return UserService.buildAuthenticationToken(root);
  }

  /**
   * The caller the test annotation sets up holds the player capability of the default tenant and
   * joins the platform Administrators group; its admin flag is not set.
   */
  private void callerJoinsTheAdministratorsGroup() {
    String callerId = testUserHolder.get().getId();
    jdbc.update(
        "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        callerId,
        PLATFORM_ADMIN_GROUP_ID);
    groupCallers.add(callerId);
    assertThat(
            jdbc.queryForObject(
                "SELECT user_admin FROM users WHERE user_id = ?", Boolean.class, callerId))
        .as("the caller holds no admin flag")
        .isFalse();
    assertThat(links("users_tenants", "tenant_id", callerId))
        .as("tenants of the caller")
        .contains(DEFAULT_TENANT_UUID);
  }

  // -- FIXTURES --

  /** A tenant with no member, besides the default one. */
  private String secondTenant() throws Exception {
    String tenantId = tenantIsolationHelper.createTenant("Tenant Y").getId();
    createdTenants.add(tenantId);
    return tenantId;
  }

  /** A plain user who is a member of the second tenant only; the write tenant is the default. */
  private Seed seedOfSecondTenant(String secondTenant) {
    String userId = userRepository.save(UserFixture.getUserWithDefaultEmail()).getId();
    seededUsers.add(userId);
    jdbc.update(
        "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        userId,
        secondTenant);
    jdbc.update(
        "UPDATE users SET user_pgp_key = ?, user_phone = ?, user_phone2 = ?, user_firstname = ?"
            + " WHERE user_id = ?",
        BEFORE_PGP,
        BEFORE_PHONE,
        BEFORE_PHONE2,
        BEFORE_FIRSTNAME,
        userId);
    tenantMembershipCacheManager.evict(userId, secondTenant);
    assertThat(links("users_tenants", "tenant_id", userId))
        .as("tenants of the target")
        .containsExactly(secondTenant);
    return new Seed(userId, DEFAULT_TENANT_UUID, false);
  }

  /** A tenant the caller manages with the capability, as its only tenant. */
  private String tenantWithCallerAs(Capability capability) throws Exception {
    String tenantId =
        tenantIsolationHelper.createTenantWithCapabilities("Tenant X", Set.of(capability)).getId();
    createdTenants.add(tenantId);
    return tenantId;
  }

  /**
   * Gives the target a known profile and the membership the case names: the write tenant, or the
   * default tenant only (the write tenant is then another one). The root user is the target of the
   * root cases, a new user is the target of the others.
   */
  private Seed seed(Target target, Membership membership, String tenantId) {
    String userId =
        target == Target.ROOT_ADMIN
            ? ADMIN_UUID
            : userRepository.save(UserFixture.getUserWithDefaultEmail()).getId();
    if (target != Target.ROOT_ADMIN) {
      seededUsers.add(userId);
    }
    if (membership == Membership.WRITE_TENANT) {
      jdbc.update(
          "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          userId,
          tenantId);
    } else {
      assertThat(tenantId)
          .as("the write tenant is not the default tenant")
          .isNotEqualTo(DEFAULT_TENANT_UUID);
      jdbc.update(
          "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          userId,
          DEFAULT_TENANT_UUID);
    }
    if (target == Target.ADMIN_GROUP_MEMBER) {
      jdbc.update(
          "INSERT INTO users_groups (user_id, group_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          userId,
          PLATFORM_ADMIN_GROUP_ID);
    }
    jdbc.update(
        "UPDATE users SET user_pgp_key = ?, user_phone = ?, user_phone2 = ?, user_firstname = ?"
            + " WHERE user_id = ?",
        BEFORE_PGP,
        BEFORE_PHONE,
        BEFORE_PHONE2,
        BEFORE_FIRSTNAME,
        userId);
    tenantMembershipCacheManager.evict(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, DEFAULT_TENANT_UUID);
    assertThat(membershipRows(userId, tenantId))
        .as("membership of the target in the write tenant, as the case names it")
        .isEqualTo(membership == Membership.WRITE_TENANT ? 1 : 0);
    assertThat(links("users_tenants", "tenant_id", userId))
        .as("tenants of the target")
        .contains(membership == Membership.WRITE_TENANT ? tenantId : DEFAULT_TENANT_UUID);
    return new Seed(userId, tenantId, membership == Membership.WRITE_TENANT);
  }

  // -- SQL, unscoped --

  private String column(String userId, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM users WHERE user_id = ?", String.class, userId);
  }

  private int membershipRows(String userId, String tenantId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM users_tenants WHERE user_id = ? AND tenant_id = ?",
        Integer.class,
        userId,
        tenantId);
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

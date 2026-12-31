package io.openaev.rest.user;

import static io.openaev.api.users.dto.UserOutput.ALIAS_FIRSTNAME;
import static io.openaev.api.users.dto.UserOutput.ALIAS_ID;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PHONE;
import static io.openaev.service.account.ExistingAccountException.ALREADY_MEMBER;
import static io.openaev.service.account.ExistingAccountException.EXISTS_OUTSIDE_TENANT;
import static io.openaev.service.account.ExistingAccountException.TYPE_MISMATCH;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.UserType;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.service.account.AccountNotAddableException;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The users route creates a user for a new e-mail, and attaches to the write tenant an existing
 * account that is a member of it and is not a platform administrator, and nobody else, unless the
 * caller is a platform administrator. A refused call answers no account. A plain member of the
 * write tenant and a new e-mail are the controls.
 *
 * <p>Each case runs through the real route, on the non-prefixed and the tenant-prefixed path, with
 * the real access check of the tenant user capability. The effect is read back from the rows, never
 * from the status.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Users route create or attach of an existing user")
class TenantUserCreateOrAttachApiTest extends ExistingAccountApiTestHelper {

  @Nested
  @WithMockUser
  @DisplayName("A user manager of tenant X, its only tenant")
  class UserManagerOfTenantX {

    @ParameterizedTest
    @CsvSource({
      "PLAIN_MEMBER, DEFAULT",
      "PLAIN_MEMBER, TENANT",
      "ADMIN_GROUP_MEMBER, DEFAULT",
      "ROOT_ADMIN, TENANT"
    })
    @DisplayName("A user manager of tenant X does not attach a user who belongs to another tenant")
    void given_userManagerOfTenantX_should_notAttachUserOfOtherTenant(Target target, Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(target, Membership.OTHER_TENANT, tenantX);

      // Act
      Answer answer = call(usersRouteOf(route, tenantX), userInputOf(account));

      // Assert
      assertNotAttachedNorAnswered(account, answer);
    }

    @Test
    @DisplayName(
        "A user manager of tenant X does not attach a member of the Administrators group who is a"
            + " member of tenant X")
    void given_userManagerOfTenantX_should_notAttachAdminGroupMember() throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(usersRouteOf(Route.TENANT, tenantX), userInputOf(account));

      // Assert
      assertNotAttachedNorAnswered(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A user manager of tenant X attaches a plain member of tenant X")
    void given_userManagerOfTenantX_should_attachPlainMember(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(usersRouteOf(route, tenantX), userInputOf(account));

      // Assert
      assertAttachedAndAnswered(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A user manager of tenant X creates a user for a new e-mail")
    void given_userManagerOfTenantX_should_createUserForNewEmail(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      String email = newEmail();

      // Act
      Answer answer = call(usersRouteOf(route, tenantX), userInput(email));

      // Assert
      UserRows created = createdAccount(email, tenantX);
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
      softly
          .assertThat(created.member())
          .as("membership of the new user in the write tenant")
          .isTrue();
      softly.assertAll();
    }
  }

  @Nested
  @DisplayName("The caller is a platform administrator")
  class PlatformAdministratorCaller {

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group attaches a user of another tenant")
    void given_adminGroupMember_should_attachUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(usersRouteOf(Route.TENANT, DEFAULT_TENANT_UUID), userInputOf(account));

      // Assert
      assertAttachedAndAnswered(account, answer);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "A member of the Administrators group attaches a user of another tenant, on the"
            + " non-prefixed route")
    void given_adminGroupMember_should_attachUserOfOtherTenantOnDefaultRoute() throws Exception {
      // Arrange
      String secondTenant = secondTenant();
      // The non-prefixed route takes every tenant of the caller: leave it in the default one only.
      tenantIsolationHelper.detachCurrentUserFromTenant(secondTenant);
      Account account = seedOfSecondTenant(secondTenant);
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(usersRouteOf(Route.DEFAULT, DEFAULT_TENANT_UUID), userInputOf(account));

      // Assert
      assertAttachedAndAnswered(account, answer);
    }

    @Test
    @WithMockUser
    @DisplayName("The root administrator attaches a user of another tenant")
    void given_rootAdministrator_should_attachUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());

      // Act
      Answer answer =
          callAs(
              usersRouteOf(Route.TENANT, DEFAULT_TENANT_UUID),
              userInputOf(account),
              helper.rootCaller());

      // Assert
      assertAttachedAndAnswered(account, answer);
    }
  }

  @Nested
  @DisplayName("The call asks to reject an existing account")
  class RejectExistingAccount {

    @ParameterizedTest
    @EnumSource(Route.class)
    @WithMockUser
    @DisplayName("RFC-OAEV-0025/TST-001 A member of the tenant is refused and nothing is written")
    void given_memberOfTenant_should_refuseAsAlreadyMember(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);
      UserRows before = helper.rowsOf(account.userId(), tenantX);

      // Act
      Answer answer = call(rejectExisting(usersRouteOf(route, tenantX)), userInputOf(account));

      // Assert
      assertConflict(answer, ALREADY_MEMBER);
      assertThat(helper.rowsOf(account.userId(), tenantX).groupIds())
          .as("groups of the member")
          .isEqualTo(before.groupIds());
    }

    @Test
    @WithMockUser
    @DisplayName(
        "RFC-OAEV-0025/TST-002 A tenant user manager gets the 403 for an account of another tenant,"
            + " whatever the type it asks for")
    void given_accountOfOtherTenant_should_keepTheForbiddenAnswer() throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      Account account = seed(Target.PLAIN_MEMBER, Membership.OTHER_TENANT, tenantX);

      // Act
      Answer answer =
          call(rejectExisting(usersRouteOf(Route.TENANT, tenantX)), serviceAccountInput(account));

      // Assert
      assertNotAttachedNorAnswered(account, answer);
    }

    @Test
    @WithMockUser
    @DisplayName(
        "RFC-OAEV-0025/TST-003 A platform administrator is told the account types differ, and nobody"
            + " is attached")
    void given_otherType_should_refuseAsTypeMismatch() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());

      // Act
      Answer answer =
          callAs(
              rejectExisting(usersRouteOf(Route.TENANT, DEFAULT_TENANT_UUID)),
              serviceAccountInput(account),
              helper.rootCaller());

      // Assert
      assertConflict(answer, TYPE_MISMATCH);
      assertThat(helper.rowsOf(account.userId(), account.tenantId()).member()).isFalse();
    }

    @Test
    @WithMockUser
    @DisplayName(
        "RFC-OAEV-0025/TST-003 A platform administrator is asked to confirm an account of another"
            + " tenant, and nobody is attached")
    void given_sameTypeOutsideTenant_should_refuseAsExistingOutsideTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());

      // Act
      Answer answer =
          callAs(
              rejectExisting(usersRouteOf(Route.TENANT, DEFAULT_TENANT_UUID)),
              userInputOf(account),
              helper.rootCaller());

      // Assert
      assertConflict(answer, EXISTS_OUTSIDE_TENANT);
      assertThat(helper.rowsOf(account.userId(), account.tenantId()).member()).isFalse();
    }

    @Test
    @WithMockUser
    @DisplayName("RFC-OAEV-0025/TST-008 A new e-mail is created")
    void given_newEmail_should_createTheUser() throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES);
      String email = newEmail();

      // Act
      Answer answer = call(rejectExisting(usersRouteOf(Route.TENANT, tenantX)), userInput(email));

      // Assert
      assertThat(answer.status()).isBetween(200, 299);
      assertThat(createdAccount(email, tenantX).member()).isTrue();
    }

    private String rejectExisting(String route) {
      return route + "?reject_existing=true";
    }

    private UserInput serviceAccountInput(Account account) {
      return UserInput.builder()
          .email(stored(account.userId()).getEmail())
          .tagIds(List.of())
          .tenantIds(List.of())
          .type(UserType.SERVICE)
          .build();
    }

    private void assertConflict(Answer answer, String code) {
      assertThat(answer.status()).as("status of the refused call").isEqualTo(409);
      assertThatJson(answer.body()).node("message").isString().isEqualTo(code);
    }
  }

  /**
   * A create or attach through the users route: nobody is attached to the write tenant, the answer
   * does not carry the account, and nothing of the profile changes.
   */
  private void assertNotAttachedNorAnswered(Account account, Answer answer) {
    UserRows rows = helper.rowsOf(account.userId(), account.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the refused call").isEqualTo(403);
    softly
        .assertThat(answer.refusal())
        .as("kind of the refusal")
        .isInstanceOf(AccountNotAddableException.class);
    softly.check(
        () ->
            assertThatJson(answer.body())
                .node("message")
                .isString()
                .isEqualTo(AccountNotAddableException.MESSAGE));
    softly
        .assertThat(rows.member())
        .as("membership of the account in the write tenant (the call answered %s)", answer.status())
        .isEqualTo(account.memberOfWriteTenant());
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(account.userId())
        .doesNotContain(BEFORE_FIRSTNAME)
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(rows.pgpKey())
        .as("pgp key of the account (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly.assertAll();
  }

  /** The control: an account that may be attached answers its own output, and is a member. */
  private void assertAttachedAndAnswered(Account account, Answer answer) {
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
    softly
        .assertThat(helper.rowsOf(account.userId(), account.tenantId()).member())
        .as("membership of the account in the write tenant")
        .isTrue();
    softly.check(
        () -> assertThatJson(answer.body()).node(ALIAS_ID).isString().isEqualTo(account.userId()));
    softly.check(
        () ->
            assertThatJson(answer.body())
                .node(ALIAS_FIRSTNAME)
                .isString()
                .isEqualTo(BEFORE_FIRSTNAME));
    softly.assertAll();
  }
}

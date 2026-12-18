package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PHONE;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.database.model.Capability;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.service.account.AccountNotAddableException;
import io.openaev.utils.mockUser.WithMockUser;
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
 * The player create by e-mail attaches to the write tenant an existing account that is a member of
 * it and is not a platform administrator, and nobody else, unless the caller is a platform
 * administrator. A refused create answers no profile. A plain member of the write tenant and a new
 * e-mail are the controls.
 *
 * <p>Each case runs through the real route, with the real access check of the player create
 * capability. The effect is read back from the rows, never from the status.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Player create by e-mail of an existing user")
class PlayerCreateTargetApiTest extends ExistingAccountApiTestHelper {

  @Nested
  @WithMockUser
  @DisplayName("A player manager of tenant X, its only tenant")
  class PlayerManagerOfTenantX {

    @ParameterizedTest
    @CsvSource({"PLAIN_MEMBER, DEFAULT", "PLAIN_MEMBER, TENANT", "ADMIN_GROUP_MEMBER, TENANT"})
    @DisplayName(
        "A player manager of tenant X does not create a player for a user who belongs to another"
            + " tenant")
    void given_playerManagerOfTenantX_should_notCreateByEmailForUserOfOtherTenant(
        Target target, Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(target, Membership.OTHER_TENANT, tenantX);

      // Act
      Answer answer = call(createRouteOf(route, tenantX), createOf(account));

      // Assert
      assertNotAttachedNorRead(account, answer);
    }

    @Test
    @DisplayName(
        "A player manager of tenant X does not create a player for a member of the Administrators"
            + " group who is a member of tenant X")
    void given_playerManagerOfTenantX_should_notCreateByEmailForAdminGroupMember()
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(createRouteOf(Route.TENANT, tenantX), createOf(account));

      // Assert
      assertNotAttachedNorRead(account, answer);
    }

    @Test
    @DisplayName("A player manager of tenant X creates a player for a plain member of tenant X")
    void given_playerManagerOfTenantX_should_createByEmailForPlainMember() throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(createRouteOf(Route.TENANT, tenantX), createOf(account));

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
      softly.check(
          () ->
              assertThatJson(answer.body()).node("user_pgp_key").isString().isEqualTo(BEFORE_PGP));
      softly
          .assertThat(helper.rowsOf(account.userId(), tenantX).member())
          .as("membership of the member in the write tenant")
          .isTrue();
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A player manager of tenant X creates a player for a new e-mail")
    void given_playerManagerOfTenantX_should_createByEmailForNewEmail(Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      String email = newEmail();

      // Act
      Answer answer = call(createRouteOf(route, tenantX), input(email, AFTER_FIRSTNAME, AFTER_PGP));

      // Assert
      assertPlayerCreated(email, tenantX, answer);
    }
  }

  @Nested
  @DisplayName("The caller is a platform administrator")
  class PlatformAdministratorCaller {

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "A member of the Administrators group creates a player for a user of another tenant")
    void given_adminGroupMember_should_createByEmailForUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(createRouteOf(Route.TENANT, DEFAULT_TENANT_UUID), createOf(account));

      // Assert
      assertAttached(account, answer);
    }

    @Test
    @WithMockUser
    @DisplayName("The root administrator creates a player for a user who belongs to another tenant")
    void given_rootAdministrator_should_createByEmailForUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());

      // Act
      Answer answer =
          callAs(
              createRouteOf(Route.TENANT, DEFAULT_TENANT_UUID),
              createOf(account),
              helper.rootCaller());

      // Assert
      assertAttached(account, answer);
    }

    private void assertAttached(Account account, Answer answer) {
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status of the create").isBetween(200, 299);
      softly
          .assertThat(helper.rowsOf(account.userId(), DEFAULT_TENANT_UUID).member())
          .as("membership of the user in the write tenant")
          .isTrue();
      softly.assertAll();
    }
  }

  /**
   * A create by e-mail writes no profile: the rule is that nobody is attached to the write tenant
   * and the answer carries no profile.
   */
  private void assertNotAttachedNorRead(Account account, Answer answer) {
    var rows = helper.rowsOf(account.userId(), account.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the refused create").isEqualTo(403);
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
        .as("membership of the user in the write tenant (the call answered %s)", answer.status())
        .isEqualTo(account.memberOfWriteTenant());
    softly
        .assertThat(answer.body())
        .as("body of the call (the call answered %s)", answer.status())
        .doesNotContain(BEFORE_PGP)
        .doesNotContain(BEFORE_PHONE);
    softly
        .assertThat(rows.pgpKey())
        .as("pgp key of the user (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly.assertAll();
  }
}

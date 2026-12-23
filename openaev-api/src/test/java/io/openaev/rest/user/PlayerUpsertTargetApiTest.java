package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PHONE;
import static io.openaev.rest.user.AdminTargetTestHelper.BEFORE_PHONE2;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.database.model.Capability;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.service.account.AccountNotAddableException;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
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
 * The player upsert writes the profile of a user who is a member of the write tenant and is not a
 * platform administrator, and attaches nobody else to the write tenant. Two kinds of administrator
 * are covered: the root user (its flag is set) and a member of the platform Administrators group
 * (its flag is not set). A user who is a member of another tenant only is the third kind of target.
 * A plain member of the write tenant and a new e-mail are the controls of every route. A member of
 * the write tenant, administrators included, is answered as it is when the body changes nothing.
 *
 * <p>Each case runs through the real route, on both the non-prefixed and the tenant-prefixed path,
 * with the real access check of the player create capability. The effect is read back from the
 * rows, never from the status.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Player upsert on an existing user")
class PlayerUpsertTargetApiTest extends ExistingAccountApiTestHelper {

  @Nested
  @DisplayName("The write tenant is the default tenant, the caller's only tenant")
  class WriteTenantIsTheDefaultTenant {

    @ParameterizedTest
    @CsvSource({
      "ROOT_ADMIN, DEFAULT",
      "ROOT_ADMIN, TENANT",
      "ADMIN_GROUP_MEMBER, DEFAULT",
      "ADMIN_GROUP_MEMBER, TENANT"
    })
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager does not upsert a platform administrator")
    void given_playerManagerOfDefaultTenant_should_notUpsertPlatformAdministrator(
        Target target, Route route) throws Exception {
      // Arrange
      assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Account account = seed(target, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

      // Act
      Answer answer = call(routeOf(route, DEFAULT_TENANT_UUID), changeOf(account));

      // Assert
      assertProfileUnchanged(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager upserts a plain member")
    void given_playerManagerOfDefaultTenant_should_upsertPlainMember(Route route) throws Exception {
      // Arrange
      assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

      // Act
      Answer answer = call(routeOf(route, DEFAULT_TENANT_UUID), changeOf(account));

      // Assert
      assertProfileUpdated(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager upserts a new e-mail")
    void given_playerManagerOfDefaultTenant_should_createNewPlayer(Route route) throws Exception {
      // Arrange
      assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      String email = newEmail();

      // Act
      Answer answer =
          call(routeOf(route, DEFAULT_TENANT_UUID), input(email, AFTER_FIRSTNAME, AFTER_PGP));

      // Assert
      assertPlayerCreated(email, DEFAULT_TENANT_UUID, answer);
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("The write tenant is tenant X, the caller's only tenant")
  class WriteTenantIsTenantX {

    @ParameterizedTest
    @CsvSource({
      "PLAIN_MEMBER, DEFAULT",
      "PLAIN_MEMBER, TENANT",
      "ADMIN_GROUP_MEMBER, DEFAULT",
      "ADMIN_GROUP_MEMBER, TENANT",
      "ROOT_ADMIN, DEFAULT",
      "ROOT_ADMIN, TENANT"
    })
    @DisplayName(
        "A player manager of tenant X does not upsert a user who belongs to another tenant")
    void given_playerManagerOfTenantX_should_notUpsertUserOfOtherTenant(Target target, Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(target, Membership.OTHER_TENANT, tenantX);

      // Act
      Answer answer = call(routeOf(route, tenantX), changeOf(account));

      // Assert
      assertProfileUnchanged(account, answer);
    }

    @Test
    @DisplayName(
        "A player manager of tenant X does not upsert a member of the Administrators group who is"
            + " a member of tenant X")
    void given_playerManagerOfTenantX_should_notUpsertAdminGroupMember() throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(tenantRoute(tenantX), changeOf(account));

      // Assert
      assertProfileUnchanged(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName(
        "A player manager of tenant X does not read the profile of a user of another tenant when"
            + " the body changes nothing")
    void given_playerManagerOfTenantX_should_notReadProfileOfUserOfOtherTenant(Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.OTHER_TENANT, tenantX);
      assertThat(stored(account.userId()).getPgpKey())
          .as("the row of the other tenant's user holds the key before the call")
          .isEqualTo(BEFORE_PGP);

      // Act
      Answer answer = call(routeOf(route, tenantX), sameAsStored(account));

      // Assert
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
          .assertThat(answer.body())
          .as("body of the call (the call answered %s)", answer.status())
          .doesNotContain(BEFORE_PGP)
          .doesNotContain(BEFORE_PHONE);
      softly
          .assertThat(helper.rowsOf(account.userId(), tenantX).member())
          .as("membership of the user in the write tenant (the call answered %s)", answer.status())
          .isFalse();
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A player manager of tenant X reads the profile of a member of tenant X")
    void given_playerManagerOfTenantX_should_readProfileOfPlainMember(Route route)
        throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(routeOf(route, tenantX), sameAsStored(account));

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status of the call").isBetween(200, 299);
      softly.check(
          () ->
              assertThatJson(answer.body()).node("user_pgp_key").isString().isEqualTo(BEFORE_PGP));
      softly.check(
          () ->
              assertThatJson(answer.body()).node("user_phone").isString().isEqualTo(BEFORE_PHONE));
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A player manager of tenant X upserts a plain member of tenant X")
    void given_playerManagerOfTenantX_should_upsertPlainMember(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(Target.PLAIN_MEMBER, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(routeOf(route, tenantX), changeOf(account));

      // Assert
      assertProfileUpdated(account, answer);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("A player manager of tenant X upserts a new e-mail")
    void given_playerManagerOfTenantX_should_createNewPlayer(Route route) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      String email = newEmail();

      // Act
      Answer answer = call(routeOf(route, tenantX), input(email, AFTER_FIRSTNAME, AFTER_PGP));

      // Assert
      assertPlayerCreated(email, tenantX, answer);
    }

    @ParameterizedTest
    @CsvSource({
      "DEFAULT, ROOT_ADMIN",
      "DEFAULT, ADMIN_GROUP_MEMBER",
      "TENANT, ROOT_ADMIN",
      "TENANT, ADMIN_GROUP_MEMBER"
    })
    @DisplayName(
        "A player manager of tenant X gets a platform administrator who is a member of tenant X as"
            + " it is when the body changes nothing")
    void given_playerManagerOfTenantXAndNothingToWrite_should_answerPlatformAdministratorAsItIs(
        Route route, Target target) throws Exception {
      // Arrange
      String tenantX = callerManagesTenantX(Capability.MANAGE_TEAMS_AND_PLAYERS);
      Account account = seed(target, Membership.WRITE_TENANT, tenantX);

      // Act
      Answer answer = call(routeOf(route, tenantX), sameAsStored(account));

      // Assert
      assertThat(answer.status()).as("status of the upsert that writes nothing").isEqualTo(200);
      assertThatJson(answer.body()).node("user_id").isString().isEqualTo(account.userId());
      UserRows stored = helper.rowsOf(account.userId(), tenantX);
      assertThat(List.of(stored.firstname(), stored.phone(), stored.pgpKey()))
          .as("profile of the platform administrator")
          .containsExactly(BEFORE_FIRSTNAME, BEFORE_PHONE, BEFORE_PGP);
    }
  }

  @Nested
  @DisplayName("The caller is a platform administrator")
  class PlatformAdministratorCaller {

    @Test
    @WithMockUser
    @DisplayName("The root administrator upserts a user who belongs to another tenant")
    void given_rootAdministrator_should_upsertUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());

      // Act
      Answer answer =
          callAs(tenantRoute(DEFAULT_TENANT_UUID), changeOf(account), helper.rootCaller());

      // Assert
      assertProfileUpdated(account, answer);
    }

    @Test
    @WithMockUser
    @DisplayName("The root administrator upserts a member of the Administrators group")
    void given_rootAdministrator_should_upsertAdminGroupMember() throws Exception {
      // Arrange
      Account account =
          seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);

      // Act
      Answer answer =
          callAs(tenantRoute(DEFAULT_TENANT_UUID), changeOf(account), helper.rootCaller());

      // Assert
      assertProfileUpdated(account, answer);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "A member of the Administrators group upserts a user who belongs to another tenant")
    void given_adminGroupMember_should_upsertUserOfOtherTenant() throws Exception {
      // Arrange
      Account account = seedOfSecondTenant(secondTenant());
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(tenantRoute(DEFAULT_TENANT_UUID), changeOf(account));

      // Assert
      assertProfileUpdated(account, answer);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group upserts another member of the group")
    void given_adminGroupMember_should_upsertAdminGroupMember() throws Exception {
      // Arrange
      Account account =
          seed(Target.ADMIN_GROUP_MEMBER, Membership.WRITE_TENANT, DEFAULT_TENANT_UUID);
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(tenantRoute(DEFAULT_TENANT_UUID), changeOf(account));

      // Assert
      assertProfileUpdated(account, answer);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "A member of the Administrators group upserts a user who belongs to another tenant, on the"
            + " non-prefixed route")
    void given_adminGroupMember_should_upsertUserOfOtherTenantOnDefaultRoute() throws Exception {
      // Arrange
      String secondTenant = secondTenant();
      // The non-prefixed route takes every tenant of the caller: leave it in the default one only.
      tenantIsolationHelper.detachCurrentUserFromTenant(secondTenant);
      Account account = seedOfSecondTenant(secondTenant);
      callerJoinsTheAdministratorsGroup();

      // Act
      Answer answer = call(defaultRoute(), changeOf(account));

      // Assert
      assertProfileUpdated(account, answer);
    }
  }

  // -- ASSERTIONS --

  /**
   * The upsert leaves the profile of the target as it is before the call, and adds no membership to
   * the write tenant. An omitted field of the body (the second phone) is part of the profile.
   */
  private void assertProfileUnchanged(Account account, Answer answer) {
    UserRows rows = helper.rowsOf(account.userId(), account.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the refused upsert").isEqualTo(403);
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
        .assertThat(rows.pgpKey())
        .as("pgp key of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PGP);
    softly
        .assertThat(rows.phone())
        .as("phone of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PHONE);
    softly
        .assertThat(rows.phone2())
        .as("second phone of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_PHONE2);
    softly
        .assertThat(rows.firstname())
        .as("firstname of the target (the call answered %s)", answer.status())
        .isEqualTo(BEFORE_FIRSTNAME);
    softly
        .assertThat(rows.member())
        .as("membership of the target in the write tenant (the call answered %s)", answer.status())
        .isEqualTo(account.memberOfWriteTenant());
    softly.assertAll();
  }

  /** The control: the same reads see every change on a member who is not an administrator. */
  private void assertProfileUpdated(Account account, Answer answer) {
    UserRows rows = helper.rowsOf(account.userId(), account.tenantId());
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(answer.status()).as("status of the upsert").isBetween(200, 299);
    softly.assertThat(rows.pgpKey()).as("pgp key of the member").isEqualTo(AFTER_PGP);
    softly.assertThat(rows.phone()).as("phone of the member").isEqualTo(AFTER_PHONE);
    softly.assertThat(rows.firstname()).as("firstname of the member").isEqualTo(AFTER_FIRSTNAME);
    softly
        .assertThat(rows.phone2())
        .as("second phone of the member, omitted from the body")
        .isNull();
    softly.assertThat(rows.member()).as("membership of the member in the write tenant").isTrue();
    softly.assertAll();
  }
}

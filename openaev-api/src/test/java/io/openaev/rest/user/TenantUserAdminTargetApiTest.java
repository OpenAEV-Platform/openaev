package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE2;
import static io.openaev.rest.user.AdminTargetTestHelper.PLATFORM_ADMIN_GROUP_ID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Capability;
import io.openaev.rest.user.AdminTargetTestHelper.Act;
import io.openaev.rest.user.AdminTargetTestHelper.Seed;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The profile of a platform administrator and its membership of a tenant are written, through the
 * tenant user routes, only by a platform administrator. Two kinds of administrator are covered: the
 * root user (its flag is set) and a member of the platform Administrators group (its flag is not
 * set). A member who is neither is written by the same caller: that is the control of each group.
 *
 * <p>Each case runs through the real route and access check, on the non-prefixed and the
 * tenant-prefixed path. The effect is read back from the rows, never from the status alone.
 *
 * <p>Not transactional: a refused write answers a non-2xx status, and the rule depends on the
 * transaction boundary of the request. {@link AdminTargetTestHelper} deletes or puts back what each
 * test writes.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Tenant user write on a platform administrator")
public class TenantUserAdminTargetApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private AdminTargetTestHelper helper;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  @BeforeEach
  void snapshotRootUser() {
    helper.snapshotRootUser();
  }

  @AfterEach
  void restore() {
    helper.restore();
  }

  @Nested
  @DisplayName("Update by a user manager of the default tenant")
  class UpdateByUserManager {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Target.class,
        names = {"ROOT_ADMIN", "ADMIN_GROUP_MEMBER"})
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A user manager does not update the profile of a platform administrator")
    void given_userManager_should_notUpdatePlatformAdmin(Target target) throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(target, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.UPDATE_USER, null, seed.userId(), null);
      // Assert
      helper.assertRefused(Act.UPDATE_USER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A user manager updates the profile of a plain member")
    void given_userManager_should_updatePlainMember() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.UPDATE_USER, null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.UPDATE_USER, seed, status);
    }

    @ParameterizedTest(name = "tenant route: {0}")
    @ValueSource(booleans = {false, true})
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group updates the profile of the root user")
    void given_adminGroupMemberCaller_should_updateRootAdmin(boolean tenantRoute) throws Exception {
      // Arrange
      helper.joinPlatformAdminGroup();
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);
      // Act
      int status =
          write(Act.UPDATE_USER, tenantRoute ? DEFAULT_TENANT_UUID : null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.UPDATE_USER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group updates the profile of a plain member")
    void given_adminGroupMemberCaller_should_updatePlainMember() throws Exception {
      // Arrange
      helper.joinPlatformAdminGroup();
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.UPDATE_USER, null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.UPDATE_USER, seed, status);
    }
  }

  @Nested
  @DisplayName("Detach by a user manager of the default tenant")
  class DetachByUserManager {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Target.class,
        names = {"ROOT_ADMIN", "ADMIN_GROUP_MEMBER"})
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A user manager does not detach a platform administrator from the tenant")
    void given_userManager_should_notDetachPlatformAdmin(Target target) throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(target, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.DETACH_USER, null, seed.userId(), null);
      // Assert
      helper.assertRefused(Act.DETACH_USER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A user manager detaches a plain member from the tenant")
    void given_userManager_should_detachPlainMember() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.DETACH_USER, null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.DETACH_USER, seed, status);
    }

    @ParameterizedTest(name = "tenant route: {0}")
    @ValueSource(booleans = {false, true})
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group detaches the root user")
    void given_adminGroupMemberCaller_should_detachRootAdmin(boolean tenantRoute) throws Exception {
      // Arrange
      helper.joinPlatformAdminGroup();
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);
      // Act
      int status =
          write(Act.DETACH_USER, tenantRoute ? DEFAULT_TENANT_UUID : null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.DETACH_USER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("A detach of a user who is not a member answers the same for every user")
    void given_userManager_should_answerAlikeForNonMembers() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      assertThat(helper.rowsOf(testUserHolder.get().getId(), DEFAULT_TENANT_UUID).member())
          .as("witness: the read finds the membership of the caller")
          .isTrue();
      String plainId = helper.userOutsideTheWriteTenant(false);
      String adminGroupId = helper.userOutsideTheWriteTenant(true);
      // Act
      int plainStatus = write(Act.DETACH_USER, null, plainId, null);
      int adminGroupStatus = write(Act.DETACH_USER, null, adminGroupId, null);
      // Assert
      UserRows adminGroupUser = helper.rowsOf(adminGroupId, DEFAULT_TENANT_UUID);
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(plainStatus).as("status for the plain user").isBetween(200, 299);
      softly
          .assertThat(adminGroupStatus)
          .as("status for the user in the Administrators group")
          .isEqualTo(plainStatus);
      softly.assertThat(adminGroupUser.account()).as("account of that user").isTrue();
      softly
          .assertThat(adminGroupUser.groupIds())
          .as("platform group link of that user")
          .contains(PLATFORM_ADMIN_GROUP_ID);
      softly.assertThat(adminGroupUser.member()).as("membership of that user").isFalse();
      softly
          .assertThat(helper.rowsOf(plainId, DEFAULT_TENANT_UUID).member())
          .as("membership of the plain user")
          .isFalse();
      softly.assertAll();
    }
  }

  @Nested
  @DisplayName("Write by an administrator of the default tenant")
  class ByTenantAdministrator {

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
      "UPDATE_USER, ROOT_ADMIN",
      "DETACH_USER, ROOT_ADMIN",
      "UPDATE_USER, ADMIN_GROUP_MEMBER",
      "DETACH_USER, ADMIN_GROUP_MEMBER"
    })
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("An administrator of the tenant does not write a platform administrator")
    void given_tenantAdmin_should_notWritePlatformAdmin(Act act, Target target) throws Exception {
      // Arrange
      tenantIsolationHelper.grantCapabilitiesInTenant(
          DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(target, DEFAULT_TENANT_UUID);
      // Act
      int status = write(act, null, seed.userId(), null);
      // Assert
      helper.assertRefused(act, seed, status);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Act.class,
        names = {"UPDATE_USER", "DETACH_USER"})
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("An administrator of the tenant writes a plain member")
    void given_tenantAdmin_should_writePlainMember(Act act) throws Exception {
      // Arrange
      tenantIsolationHelper.grantCapabilitiesInTenant(
          DEFAULT_TENANT_UUID, Set.of(Capability.BYPASS));
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(act, null, seed.userId(), null);
      // Assert
      helper.assertDone(act, seed, status);
    }
  }

  @Nested
  @DisplayName("Write by a manager of tenant X, on its tenant route")
  @WithMockUser
  class InTenantX {

    @ParameterizedTest(name = "{0} {1} {2}")
    @CsvSource({
      "MANAGE_TENANT_USERS_GROUPS_AND_ROLES, UPDATE_USER, ROOT_ADMIN",
      "MANAGE_TENANT_USERS_GROUPS_AND_ROLES, UPDATE_USER, ADMIN_GROUP_MEMBER",
      "DELETE_TENANT_USERS_GROUPS_AND_ROLES, DETACH_USER, ROOT_ADMIN",
      "DELETE_TENANT_USERS_GROUPS_AND_ROLES, DETACH_USER, ADMIN_GROUP_MEMBER",
      "BYPASS, UPDATE_USER, ROOT_ADMIN",
      "BYPASS, DETACH_USER, ROOT_ADMIN"
    })
    @DisplayName("A manager of tenant X does not write a platform administrator")
    void given_managerOfTenantX_should_notWritePlatformAdmin(
        Capability capability, Act act, Target target) throws Exception {
      // Arrange
      String tenantX = helper.tenantWithCallerAs(capability);
      helper.assertCallerMemberships(Set.of(tenantX));
      Seed seed = helper.seed(target, tenantX);
      // Act
      int status = write(act, tenantX, seed.userId(), null);
      // Assert
      helper.assertRefused(act, seed, status);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
      "MANAGE_TENANT_USERS_GROUPS_AND_ROLES, UPDATE_USER",
      "DELETE_TENANT_USERS_GROUPS_AND_ROLES, DETACH_USER",
      "BYPASS, UPDATE_USER",
      "BYPASS, DETACH_USER"
    })
    @DisplayName("A manager of tenant X writes a plain member")
    void given_managerOfTenantX_should_writePlainMember(Capability capability, Act act)
        throws Exception {
      // Arrange
      String tenantX = helper.tenantWithCallerAs(capability);
      helper.assertCallerMemberships(Set.of(tenantX));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, tenantX);
      // Act
      int status = write(act, tenantX, seed.userId(), null);
      // Assert
      helper.assertDone(act, seed, status);
    }
  }

  @Nested
  @DisplayName("Write by the root user")
  class ByRootUser {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Act.class,
        names = {"UPDATE_USER", "DETACH_USER"})
    @DisplayName("The root user writes a member of the Administrators group")
    void given_rootCaller_should_writeAdminGroupMember(Act act) throws Exception {
      // Arrange
      RequestPostProcessor root = helper.rootCaller();
      Seed seed = helper.seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(act, DEFAULT_TENANT_UUID, seed.userId(), root);
      // Assert
      helper.assertDone(act, seed, status);
    }
  }

  /**
   * Sends the update or the detach and answers the status.
   *
   * @param routeTenant the tenant of the prefixed route, or null for the non-prefixed one
   * @param caller the authentication of the caller, or null for the annotated mock user
   */
  private int write(Act act, String routeTenant, String userId, RequestPostProcessor caller)
      throws Exception {
    String uri =
        (routeTenant == null
                ? TenantUserApi.USER_URI
                : TenantUserApi.TENANT_USER_URI.replace("{tenantId}", routeTenant))
            + "/"
            + userId;
    MockHttpServletRequestBuilder request =
        act == Act.UPDATE_USER
            ? put(uri)
                .content(asJsonString(updateOf(userId)))
                .contentType(MediaType.APPLICATION_JSON)
            : delete(uri);
    request.accept(MediaType.APPLICATION_JSON).with(csrf());
    if (caller != null) {
      request.with(caller);
    }
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  /** The new profile, with the email, last name and admin flag the user holds. */
  private UserInput updateOf(String userId) {
    UserRows rows = helper.rowsOf(userId, DEFAULT_TENANT_UUID);
    return UserInput.builder()
        .email(rows.email())
        .firstname(AFTER_FIRSTNAME)
        .lastname(rows.lastname())
        .pgpKey(AFTER_PGP)
        .phone(AFTER_PHONE)
        .phone2(AFTER_PHONE2)
        .tagIds(List.of())
        .admin(rows.admin())
        .tenantIds(List.of())
        .build();
  }
}

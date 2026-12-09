package io.openaev.rest.user;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_FIRSTNAME;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PGP;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE;
import static io.openaev.rest.user.AdminTargetTestHelper.AFTER_PHONE2;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.rest.user.AdminTargetTestHelper.Act;
import io.openaev.rest.user.AdminTargetTestHelper.Seed;
import io.openaev.rest.user.AdminTargetTestHelper.Target;
import io.openaev.rest.user.AdminTargetTestHelper.UserRows;
import io.openaev.rest.user.form.player.PlayerBulkProcessingInput;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.utils.mockUser.TestUserHolder;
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
 * A platform administrator is updated through the players routes only by a platform administrator,
 * and is never deleted through them, a single or a bulk delete alike. The two kinds of
 * administrator of {@link TenantUserAdminTargetApiTest} are covered, with a plain member as the
 * control of each group.
 *
 * <p>Not transactional, for the reason {@link TenantUserAdminTargetApiTest} gives.
 */
@TestInstance(PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Player write on a platform administrator")
public class PlayerAdminTargetApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private AdminTargetTestHelper helper;
  @Autowired private TestUserHolder testUserHolder;

  @BeforeEach
  void snapshotRootUser() {
    helper.snapshotRootUser();
  }

  @AfterEach
  void restore() {
    helper.restore();
  }

  @Nested
  @DisplayName("Delete by a player manager of the default tenant")
  class DeleteByPlayerManager {

    @Test
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager does not delete a member of the Administrators group")
    void given_playerManager_should_notDeleteAdminGroupMember() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.DELETE_PLAYER, null, seed.userId(), null);
      // Assert
      helper.assertRefused(Act.DELETE_PLAYER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager deletes a plain member")
    void given_playerManager_should_deletePlainMember() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.DELETE_PLAYER, null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.DELETE_PLAYER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager does not delete its own account")
    void given_playerManager_should_notDeleteOwnAccount() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      String callerId = testUserHolder.get().getId();
      // Act
      int status = write(Act.DELETE_PLAYER, null, callerId, null);
      // Assert
      UserRows callerRows = helper.rowsOf(callerId, DEFAULT_TENANT_UUID);
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(status).as("status of the delete").isEqualTo(403);
      softly.assertThat(callerRows.account()).as("account of the caller").isTrue();
      softly.assertThat(callerRows.member()).as("membership of the caller").isTrue();
      softly.assertAll();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Target.class,
        names = {"ROOT_ADMIN", "ADMIN_GROUP_MEMBER"})
    @WithMockUser(
        withCapabilities = {Capability.DELETE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A bulk delete skips a platform administrator and deletes a plain member")
    void given_playerManager_should_bulkDeleteOnlyPlainMember(Target target) throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed admin = helper.seed(target, DEFAULT_TENANT_UUID);
      Seed plain = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = bulkDelete(List.of(admin.userId(), plain.userId()));
      // Assert
      UserRows adminRows = helper.rowsOf(admin.userId(), DEFAULT_TENANT_UUID);
      UserRows plainRows = helper.rowsOf(plain.userId(), DEFAULT_TENANT_UUID);
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(status).as("status of the bulk delete").isBetween(200, 299);
      softly.assertThat(adminRows.account()).as("account of the administrator").isTrue();
      softly.assertThat(adminRows.member()).as("membership of the administrator").isTrue();
      softly.assertThat(plainRows.account()).as("account of the plain member").isFalse();
      softly.assertThat(plainRows.member()).as("membership of the plain member").isFalse();
      softly.assertAll();
    }
  }

  @Nested
  @DisplayName("Update by a player manager of the default tenant")
  class UpdateByPlayerManager {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Target.class,
        names = {"ROOT_ADMIN", "ADMIN_GROUP_MEMBER"})
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager does not update a platform administrator")
    void given_playerManager_should_notUpdatePlatformAdmin(Target target) throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(target, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.UPDATE_PLAYER, null, seed.userId(), null);
      // Assert
      helper.assertRefused(Act.UPDATE_PLAYER, seed, status);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A player manager updates a plain member")
    void given_playerManager_should_updatePlainMember() throws Exception {
      // Arrange
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status = write(Act.UPDATE_PLAYER, null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.UPDATE_PLAYER, seed, status);
    }

    @ParameterizedTest(name = "tenant route: {0}")
    @ValueSource(booleans = {false, true})
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_TEAMS_AND_PLAYERS},
        autoJoinDefaultTenant = true)
    @DisplayName("A member of the Administrators group updates the root user")
    void given_adminGroupMemberCaller_should_updateRootAdmin(boolean tenantRoute) throws Exception {
      // Arrange
      helper.joinPlatformAdminGroup();
      helper.assertCallerMemberships(Set.of(DEFAULT_TENANT_UUID));
      Seed seed = helper.seed(Target.ROOT_ADMIN, DEFAULT_TENANT_UUID);
      // Act
      int status =
          write(Act.UPDATE_PLAYER, tenantRoute ? DEFAULT_TENANT_UUID : null, seed.userId(), null);
      // Assert
      helper.assertDone(Act.UPDATE_PLAYER, seed, status);
    }
  }

  @Nested
  @DisplayName("Delete by the root user")
  class ByRootUser {

    @ParameterizedTest(name = "tenant route: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("The root user does not delete a member of the Administrators group")
    void given_rootCaller_should_notDeleteAdminGroupMember(boolean tenantRoute) throws Exception {
      // Arrange
      RequestPostProcessor root = helper.rootCaller();
      Seed seed = helper.seed(Target.ADMIN_GROUP_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status =
          write(Act.DELETE_PLAYER, tenantRoute ? DEFAULT_TENANT_UUID : null, seed.userId(), root);
      // Assert
      helper.assertRefused(Act.DELETE_PLAYER, seed, status);
    }

    @ParameterizedTest(name = "tenant route: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("The root user deletes a plain member")
    void given_rootCaller_should_deletePlainMember(boolean tenantRoute) throws Exception {
      // Arrange
      RequestPostProcessor root = helper.rootCaller();
      Seed seed = helper.seed(Target.PLAIN_MEMBER, DEFAULT_TENANT_UUID);
      // Act
      int status =
          write(Act.DELETE_PLAYER, tenantRoute ? DEFAULT_TENANT_UUID : null, seed.userId(), root);
      // Assert
      helper.assertDone(Act.DELETE_PLAYER, seed, status);
    }
  }

  @Nested
  @DisplayName("Write by a player manager of tenant X, on its tenant route")
  @WithMockUser
  class InTenantX {

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
      "DELETE_TEAMS_AND_PLAYERS, DELETE_PLAYER",
      "MANAGE_TEAMS_AND_PLAYERS, UPDATE_PLAYER"
    })
    @DisplayName("A player manager of tenant X does not write a member of the Administrators group")
    void given_playerManagerOfTenantX_should_notWriteAdminGroupMember(
        Capability capability, Act act) throws Exception {
      // Arrange
      String tenantX = helper.tenantWithCallerAs(capability);
      helper.assertCallerMemberships(Set.of(tenantX));
      Seed seed = helper.seed(Target.ADMIN_GROUP_MEMBER, tenantX);
      // Act
      int status = write(act, tenantX, seed.userId(), null);
      // Assert
      helper.assertRefused(act, seed, status);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
      "DELETE_TEAMS_AND_PLAYERS, DELETE_PLAYER",
      "MANAGE_TEAMS_AND_PLAYERS, UPDATE_PLAYER"
    })
    @DisplayName("A player manager of tenant X writes a plain member")
    void given_playerManagerOfTenantX_should_writePlainMember(Capability capability, Act act)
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

  /**
   * Sends the update or the delete and answers the status.
   *
   * @param routeTenant the tenant of the prefixed route, or null for the non-prefixed one
   * @param caller the authentication of the caller, or null for the annotated mock user
   */
  private int write(Act act, String routeTenant, String userId, RequestPostProcessor caller)
      throws Exception {
    String uri =
        (routeTenant == null
                ? PlayerApi.PLAYER_URI
                : PlayerApi.TENANT_PLAYER_URI.replace("{tenantId}", routeTenant))
            + "/"
            + userId;
    MockHttpServletRequestBuilder request =
        act == Act.UPDATE_PLAYER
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

  /** The new profile, with the email and last name the user holds. */
  private PlayerInput updateOf(String userId) {
    UserRows rows = helper.rowsOf(userId, DEFAULT_TENANT_UUID);
    PlayerInput input = new PlayerInput();
    input.setEmail(rows.email());
    input.setFirstname(AFTER_FIRSTNAME);
    input.setLastname(rows.lastname());
    input.setPgpKey(AFTER_PGP);
    input.setPhone(AFTER_PHONE);
    input.setPhone2(AFTER_PHONE2);
    return input;
  }

  private int bulkDelete(List<String> userIds) throws Exception {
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
}

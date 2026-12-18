package io.openaev.api.platform.users;

import static io.openaev.api.platform.users.PlatformUserApi.PLATFORM_USERS_URI;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.service.UserGroupMembershipService;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Only a platform administrator updates or deletes a platform administrator through the platform
 * user routes. A platform administrator holds the admin flag, or the all-rights capability through
 * a group that belongs to no tenant.
 *
 * <p>Not {@code @Transactional}: a refused write answers a non-2xx status. Rows are read back
 * through the repository in a transaction of their own, and deleted in {@link #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Platform user writes on a platform administrator")
class PlatformUserAdminTargetApiTest extends IntegrationTest {

  private static final String BEFORE_FIRSTNAME = "BeforeFirstname";
  private static final String AFTER_FIRSTNAME = "AfterFirstname";

  enum Route {
    UPDATE,
    DELETE
  }

  enum TargetKind {
    FLAG_ADMIN,
    ALL_RIGHTS_GROUP_MEMBER,
    PLAIN_USER
  }

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository userRepository;
  @Autowired private UserComposer userComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private UserGroupMembershipService userGroupMembershipService;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private TestUserHolder testUserHolder;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private PlatformRoleComposer.Composer allRightsRole;
  private PlatformGroupComposer.Composer allRightsGroup;
  private final List<String> allRightsMembers = new ArrayList<>();

  @BeforeEach
  void setUp() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    userComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    allRightsRole =
        platformRoleComposer.forPlatformRole(
            PlatformRoleFixture.getPlatformRole(
                "all-rights-" + UUID.randomUUID(), Set.of(Capability.BYPASS)));
    allRightsGroup =
        platformGroupComposer
            .forPlatformGroup(
                PlatformGroupFixture.getPlatformGroup("all-rights-" + UUID.randomUUID()))
            .withRole(allRightsRole)
            .persist();
  }

  @AfterEach
  void cleanUp() {
    tenantScopedTransaction.executeAsPlatformWrite(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> {
          allRightsMembers.forEach(
              userId ->
                  userGroupMembershipService.removeMembership(
                      userId, allRightsGroup.get().getId()));
          userComposer.generatedItems.forEach(userRepository::delete);
          allRightsGroup.delete();
          allRightsRole.delete();
        });
    allRightsMembers.clear();
  }

  static Stream<Arguments> administratorTargets() {
    return Stream.of(Route.values())
        .flatMap(
            route ->
                Stream.of(TargetKind.FLAG_ADMIN, TargetKind.ALL_RIGHTS_GROUP_MEMBER)
                    .map(kind -> Arguments.of(route, kind)));
  }

  @Nested
  @DisplayName("A caller who is not a platform administrator")
  class Refusals {

    @ParameterizedTest
    @MethodSource(
        "io.openaev.api.platform.users.PlatformUserAdminTargetApiTest#administratorTargets")
    @WithMockUser(
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES, Capability.BYPASS},
        autoJoinDefaultTenant = true)
    @DisplayName("given_managerWithAllRightsInATenant_should_refuseTheWrite")
    void given_managerWithAllRightsInATenant_should_refuseTheWrite(Route route, TargetKind kind)
        throws Exception {
      assertRefused(route, kind);
    }

    @ParameterizedTest
    @MethodSource(
        "io.openaev.api.platform.users.PlatformUserAdminTargetApiTest#administratorTargets")
    @WithMockUser(
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("given_manager_should_refuseTheWrite")
    void given_manager_should_refuseTheWrite(Route route, TargetKind kind) throws Exception {
      assertRefused(route, kind);
    }

    private void assertRefused(Route route, TargetKind kind) throws Exception {
      // Arrange
      User target = seed(kind);

      // Act
      int status = call(route, target);

      // Assert
      assertThat(status).isEqualTo(403);
      assertThat(firstnameOf(target)).contains(BEFORE_FIRSTNAME);
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(Route.class)
    @WithMockUser(
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("given_manager_should_writeAPlainUser")
    void given_manager_should_writeAPlainUser(Route route) throws Exception {
      assertWritten(route, TargetKind.PLAIN_USER);
    }

    @ParameterizedTest
    @MethodSource(
        "io.openaev.api.platform.users.PlatformUserAdminTargetApiTest#administratorTargets")
    @WithMockUser(
        isAdmin = true,
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("given_adminFlag_should_writeAPlatformAdministrator")
    void given_adminFlag_should_writeAPlatformAdministrator(Route route, TargetKind kind)
        throws Exception {
      assertWritten(route, kind);
    }

    @ParameterizedTest
    @MethodSource(
        "io.openaev.api.platform.users.PlatformUserAdminTargetApiTest#administratorTargets")
    @WithMockUser(
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("given_allRightsGroupMember_should_writeAPlatformAdministrator")
    void given_allRightsGroupMember_should_writeAPlatformAdministrator(Route route, TargetKind kind)
        throws Exception {
      // Arrange: the caller joins a platform group holding all rights
      joinAllRightsGroup(testUserHolder.get().getId());
      assertWritten(route, kind);
    }

    private void assertWritten(Route route, TargetKind kind) throws Exception {
      // Arrange
      User target = seed(kind);

      // Act
      int status = call(route, target);

      // Assert
      if (route == Route.UPDATE) {
        assertThat(status).isEqualTo(200);
        assertThat(firstnameOf(target)).contains(AFTER_FIRSTNAME);
      } else {
        assertThat(status).isEqualTo(204);
        assertThat(firstnameOf(target)).isEmpty();
      }
    }
  }

  // -- CALLS --

  private int call(Route route, User target) throws Exception {
    String uri = PLATFORM_USERS_URI + "/" + target.getId();
    MockHttpServletRequestBuilder request =
        route == Route.DELETE
            ? delete(uri)
            : put(uri)
                .content(
                    asJsonString(
                        new UserInput(
                            target.getEmail(),
                            AFTER_FIRSTNAME,
                            target.getLastname(),
                            null,
                            null,
                            null,
                            null,
                            null,
                            List.of(),
                            target.isAdmin(),
                            List.of())));
    return mvc.perform(
            request
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  // -- FIXTURES --

  private User seed(TargetKind kind) {
    User user =
        userComposer
            .forUser(
                UserFixture.getUser(
                    BEFORE_FIRSTNAME,
                    "Lastname",
                    UUID.randomUUID() + "@unittests.invalid",
                    kind == TargetKind.FLAG_ADMIN))
            .persist()
            .get();
    if (kind == TargetKind.ALL_RIGHTS_GROUP_MEMBER) {
      joinAllRightsGroup(user.getId());
    }
    return user;
  }

  private void joinAllRightsGroup(String userId) {
    tenantScopedTransaction.execute(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> userGroupMembershipService.addMembership(userId, allRightsGroup.get().getId()));
    allRightsMembers.add(userId);
  }

  /** The stored first name of the user, empty once the row is gone. */
  private Optional<String> firstnameOf(User user) {
    return tenantScopedTransaction.execute(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> userRepository.findById(user.getId()).map(User::getFirstname));
  }
}

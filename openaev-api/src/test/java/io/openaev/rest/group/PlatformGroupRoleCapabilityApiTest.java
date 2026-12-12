package io.openaev.rest.group;

import static io.openaev.api.groups.PlatformGroupApi.PLATFORM_GROUPS_URI;
import static io.openaev.api.platform.roles.PlatformRoleApi.PLATFORM_ROLES_URI;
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
import io.openaev.api.groups.PlatformGroupUpdateRolesInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Updating or deleting a platform group or role takes holding, at the platform level, every
 * capability the write adds or removes, the rule of the tenant groups and roles. A capability or a
 * role that stays in place takes nothing.
 *
 * <p>Not {@code @Transactional}: a refused write answers a non-2xx status. Rows are read back
 * through the repositories in a transaction of their own, and deleted in {@link #cleanUp}.
 */
@TestInstance(PER_CLASS)
@DisplayName("Platform group and role writes by capability")
class PlatformGroupRoleCapabilityApiTest extends IntegrationTest {

  // Held by the caller of every case: each annotation spells it out, it takes no field.
  private static final Capability HELD = Capability.MANAGE_PLATFORM_SESSIONS;

  enum Site {
    GROUP_ROLES_UPDATE,
    GROUP_DELETE,
    ROLE_UPDATE,
    ROLE_DELETE
  }

  /** The group and the role a case writes, and a second role to put on the group. */
  private record Target(Group group, Role role, Role otherRole) {}

  /**
   * What a read finds of a target: the roles of the group, and the role's name and capabilities.
   */
  private record Stored(
      Optional<Set<String>> groupRoleIds,
      Optional<String> roleName,
      List<Capability> capabilities) {}

  @Autowired private MockMvc mvc;
  @Autowired private GroupRepository groupRepository;
  @Autowired private RoleRepository roleRepository;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private final List<PlatformGroupComposer.Composer> groups = new ArrayList<>();
  private final List<PlatformRoleComposer.Composer> roles = new ArrayList<>();

  @BeforeEach
  void setUp() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    platformGroupComposer.reset();
    platformRoleComposer.reset();
  }

  @AfterEach
  void cleanUp() {
    tenantScopedTransaction.executeAsPlatformWrite(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> {
          groups.forEach(group -> groupRepository.deleteById(group.get().getId()));
          roles.forEach(role -> roleRepository.deleteById(role.get().getId()));
        });
    groups.clear();
    roles.clear();
  }

  @Nested
  @DisplayName("A caller who holds the management capability but not all rights")
  class Refusals {

    @ParameterizedTest
    @EnumSource(Site.class)
    @WithMockUser(
        withCapabilities = {
          Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.MANAGE_PLATFORM_SESSIONS
        },
        autoJoinDefaultTenant = true)
    @DisplayName("given_managerWithoutTheCapabilities_should_refuseTheWrite")
    void given_managerWithoutTheCapabilities_should_refuseTheWrite(Site site) throws Exception {
      // Arrange
      Target target = target(Capability.BYPASS);
      Stored before = read(target);

      // Act
      int status = call(site, target, false);

      // Assert
      assertThat(status).isEqualTo(400);
      assertThat(read(target)).isEqualTo(before);
      assertThat(before.groupRoleIds()).contains(Set.of(target.role().getId()));
      assertThat(before.capabilities()).containsExactly(Capability.BYPASS);
    }
  }

  @Nested
  @DisplayName("A write that leaves in place what the caller does not hold")
  class LeftInPlace {

    @ParameterizedTest
    @EnumSource(
        value = Site.class,
        names = {"GROUP_ROLES_UPDATE", "ROLE_UPDATE"})
    @WithMockUser(
        withCapabilities = {
          Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.MANAGE_PLATFORM_SESSIONS
        },
        autoJoinDefaultTenant = true)
    @DisplayName("given_managerWithoutTheCapabilities_should_writeTheRest")
    void given_managerWithoutTheCapabilities_should_writeTheRest(Site site) throws Exception {
      // Arrange
      Target target = target(Capability.BYPASS);

      // Act
      int status = call(site, target, true);

      // Assert
      assertThat(status).isEqualTo(200);
      Stored after = read(target);
      if (site == Site.GROUP_ROLES_UPDATE) {
        assertThat(after.groupRoleIds())
            .contains(Set.of(target.role().getId(), target.otherRole().getId()));
      } else {
        assertThat(after.roleName()).contains(renamed(target));
        assertThat(after.capabilities()).containsExactly(Capability.BYPASS);
      }
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @ParameterizedTest
    @EnumSource(Site.class)
    @WithMockUser(
        withCapabilities = {
          Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES,
          Capability.MANAGE_PLATFORM_SESSIONS
        },
        autoJoinDefaultTenant = true)
    @DisplayName("given_managerHoldingTheCapabilities_should_writeTheTarget")
    void given_managerHoldingTheCapabilities_should_writeTheTarget(Site site) throws Exception {
      // Arrange
      Target target = target(HELD);

      // Act and Assert
      assertWritten(site, target);
    }

    @ParameterizedTest
    @EnumSource(Site.class)
    @WithMockUser(
        isAdmin = true,
        withCapabilities = {Capability.DELETE_PLATFORM_USERS_GROUPS_AND_ROLES},
        autoJoinDefaultTenant = true)
    @DisplayName("given_platformAdministrator_should_writeATargetHoldingAllRights")
    void given_platformAdministrator_should_writeATargetHoldingAllRights(Site site)
        throws Exception {
      // Arrange
      Target target = target(Capability.BYPASS);

      // Act and Assert
      assertWritten(site, target);
    }

    private void assertWritten(Site site, Target target) throws Exception {
      // Act
      int status = call(site, target, false);

      // Assert
      Stored after = read(target);
      switch (site) {
        case GROUP_ROLES_UPDATE -> {
          assertThat(status).isEqualTo(200);
          assertThat(after.groupRoleIds()).contains(Set.of(target.otherRole().getId()));
        }
        case GROUP_DELETE -> {
          assertThat(status).isEqualTo(204);
          assertThat(after.groupRoleIds()).isEmpty();
        }
        case ROLE_UPDATE -> {
          assertThat(status).isEqualTo(200);
          assertThat(after.roleName()).contains(renamed(target));
        }
        case ROLE_DELETE -> {
          assertThat(status).isEqualTo(204);
          assertThat(after.roleName()).isEmpty();
        }
      }
    }
  }

  // -- CALLS --

  /** Replaces the group's role, or the role's capabilities, unless {@code inPlace} leaves them. */
  private int call(Site site, Target target, boolean inPlace) throws Exception {
    String groupUri = PLATFORM_GROUPS_URI + "/" + target.group().getId();
    String roleUri = PLATFORM_ROLES_URI + "/" + target.role().getId();
    List<String> roleIds =
        inPlace
            ? List.of(target.role().getId(), target.otherRole().getId())
            : List.of(target.otherRole().getId());
    Set<Capability> capabilities = inPlace ? target.role().getCapabilities() : Set.of(HELD);
    MockHttpServletRequestBuilder request =
        switch (site) {
          case GROUP_ROLES_UPDATE ->
              put(groupUri + "/platform-roles")
                  .content(asJsonString(new PlatformGroupUpdateRolesInput(roleIds)));
          case GROUP_DELETE -> delete(groupUri);
          case ROLE_UPDATE ->
              put(roleUri).content(asJsonString(new RoleInput(renamed(target), "d", capabilities)));
          case ROLE_DELETE -> delete(roleUri);
        };
    return mvc.perform(
            request
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private static String renamed(Target target) {
    return "renamed-" + target.role().getId();
  }

  // -- FIXTURES --

  /** A platform group holding a role of {@code capability}, and a second role held by anyone. */
  private Target target(Capability capability) {
    PlatformRoleComposer.Composer role =
        platformRoleComposer.forPlatformRole(
            PlatformRoleFixture.getPlatformRole("role-" + UUID.randomUUID(), Set.of(capability)));
    PlatformRoleComposer.Composer otherRole =
        platformRoleComposer
            .forPlatformRole(
                PlatformRoleFixture.getPlatformRole("other-" + UUID.randomUUID(), Set.of(HELD)))
            .persist();
    PlatformGroupComposer.Composer group =
        platformGroupComposer
            .forPlatformGroup(PlatformGroupFixture.getPlatformGroup("group-" + UUID.randomUUID()))
            .withRole(role)
            .persist();
    groups.add(group);
    roles.add(role);
    roles.add(otherRole);
    return new Target(group.get(), role.get(), otherRole.get());
  }

  /** Reads the target's rows in a transaction of their own; a row that is gone reads empty. */
  private Stored read(Target target) {
    return tenantScopedTransaction.execute(
        TxCtx.forTenant(DEFAULT_TENANT_UUID),
        () -> {
          Optional<Role> role = roleRepository.findById(target.role().getId());
          return new Stored(
              groupRepository
                  .findById(target.group().getId())
                  .map(group -> groupRepository.findRoleIdsByGroupId(group.getId())),
              role.map(Role::getName),
              role.map(r -> r.getCapabilities().stream().sorted().toList()).orElse(List.of()));
        });
  }
}

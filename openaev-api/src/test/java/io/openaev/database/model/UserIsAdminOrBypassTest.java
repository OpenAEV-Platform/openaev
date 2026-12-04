package io.openaev.database.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.api.users.dto.UserMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("A holder of BYPASS passes isAdminOrBypass in the terms of the permission check")
class UserIsAdminOrBypassTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";

  private static User userInGroups(Group... groups) {
    User user = new User();
    user.setId("holder");
    user.getUnscopedGroups().addAll(List.of(groups));
    return user;
  }

  private static Group group(String tenantId, Capability... capabilities) {
    Group group = new Group();
    group.setTenant(tenantId == null ? null : new Tenant(tenantId));
    Role role = new Role();
    role.setCapabilities(Set.of(capabilities));
    group.setRoles(List.of(role));
    return group;
  }

  @Nested
  @DisplayName("A platform BYPASS")
  class PlatformBypass {

    @Test
    @DisplayName("passes in the tenant of a view and on the platform rights alone")
    void given_platformBypass_should_passEverywhere() {
      // Arrange
      User holder = userInGroups(group(null, Capability.BYPASS));

      // Act + Assert
      assertThat(holder.hasPlatformBypass()).isTrue();
      assertThat(UserMapper.withRightsIn(holder, TENANT_A).isAdminOrBypass()).isTrue();
      assertThat(UserMapper.withRightsIn(holder, TENANT_B).isAdminOrBypass()).isTrue();
      assertThat(UserMapper.withPlatformRightsOnly(holder).isAdminOrBypass()).isTrue();
    }
  }

  @Nested
  @DisplayName("A tenant BYPASS")
  class TenantBypass {

    @Test
    @DisplayName("passes in its own tenant only")
    void given_tenantBypassInA_should_passInAOnly() {
      // Arrange
      User holder = userInGroups(group(TENANT_A, Capability.BYPASS));

      // Act + Assert
      assertThat(UserMapper.withRightsIn(holder, TENANT_A).isAdminOrBypass()).isTrue();
      assertThat(UserMapper.withRightsIn(holder, TENANT_B).isAdminOrBypass()).isFalse();
    }

    @Test
    @DisplayName("does not pass on the platform rights, nor on a user no view describes")
    void given_tenantBypassInA_should_notPassWithoutTenant() {
      // Arrange
      User holder = userInGroups(group(TENANT_A, Capability.BYPASS));

      // Act + Assert
      assertThat(UserMapper.withPlatformRightsOnly(holder).isAdminOrBypass()).isFalse();
      assertThat(holder.isAdminOrBypass()).isFalse();
    }
  }

  @Nested
  @DisplayName("A user without BYPASS")
  class NoBypass {

    @Test
    @DisplayName("does not pass, whatever the capabilities it holds")
    void given_noBypass_should_notPass() {
      // Arrange
      User holder =
          userInGroups(
              group(TENANT_A, Capability.ACCESS_ASSESSMENT, Capability.DELETE_ASSESSMENT),
              group(null, Capability.ACCESS_PAYLOADS));

      // Act + Assert
      assertThat(UserMapper.withRightsIn(holder, TENANT_A).isAdminOrBypass()).isFalse();
    }
  }

  @Nested
  @DisplayName("The root administrator")
  class RootAdministrator {

    @Test
    @DisplayName("passes with no group at all")
    void given_admin_should_pass() {
      // Arrange
      User admin = new User();
      admin.setAdmin(true);

      // Act + Assert
      assertThat(admin.isAdminOrBypass()).isTrue();
    }
  }
}

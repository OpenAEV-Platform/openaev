package io.openaev.api.users.dto;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A rights view counts the groups of its own tenant and the platform groups, never the groups the
 * caller holds in another tenant, whatever the caller loaded.
 */
@DisplayName("The rights view of a user in one tenant")
class UserRightsViewTest {

  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String TENANT_B = "tenant-b-of-the-rights-view";

  private static Group groupWith(String tenantId, Capability capability) {
    Role role = new Role();
    role.setCapabilities(Set.of(capability));
    Group group = new Group();
    group.setTenant(tenantId == null ? null : new Tenant(tenantId));
    group.getRoles().add(role);
    return group;
  }

  private static User callerOfDefaultAndB() {
    User user = new User();
    user.getUnscopedGroups().add(groupWith(DEFAULT_TENANT, Capability.LAUNCH_ASSESSMENT));
    user.getUnscopedGroups().add(groupWith(TENANT_B, Capability.MANAGE_FINDINGS));
    user.getUnscopedGroups().add(groupWith(null, Capability.ACCESS_PLATFORM_SETTINGS));
    return user;
  }

  @Nested
  @DisplayName("Given a caller whose groups of the default tenant and of B are all loaded")
  class BothTenantsLoaded {

    @Test
    @DisplayName(
        "the view in B counts B's groups and the platform groups, not the default tenant's")
    void given_viewInB_should_notCountDefaultTenantGroups() {
      // Arrange
      User caller = callerOfDefaultAndB();

      // Act
      Set<Capability> inB = UserMapper.withRightsIn(caller, TENANT_B).getCapabilities();

      // Assert
      assertThat(inB)
          .contains(Capability.MANAGE_FINDINGS, Capability.ACCESS_PLATFORM_SETTINGS)
          .doesNotContain(Capability.LAUNCH_ASSESSMENT);
    }

    @Test
    @DisplayName(
        "the view in the default tenant counts its groups and the platform groups, not B's")
    void given_viewInDefaultTenant_should_notCountGroupsOfB() {
      // Arrange
      User caller = callerOfDefaultAndB();

      // Act
      Set<Capability> inDefault = UserMapper.withRightsIn(caller, DEFAULT_TENANT).getCapabilities();

      // Assert
      assertThat(inDefault)
          .contains(Capability.LAUNCH_ASSESSMENT, Capability.ACCESS_PLATFORM_SETTINGS)
          .doesNotContain(Capability.MANAGE_FINDINGS);
    }
  }

  @Nested
  @DisplayName("Given a view of platform rights only")
  class PlatformRightsView {

    @Test
    @DisplayName("a view in B of it holds no tenant and counts the platform groups alone")
    void given_platformViewAskedForRightsInB_should_stayPlatformOnly() {
      // Arrange
      User platformView = UserMapper.withPlatformRightsOnly(callerOfDefaultAndB());

      // Act
      User inB = UserMapper.withRightsIn(platformView, TENANT_B);

      // Assert
      assertThat(inB.scopedTenantId()).isNull();
      assertThat(inB.getCapabilities()).containsExactly(Capability.ACCESS_PLATFORM_SETTINGS);
    }
  }
}

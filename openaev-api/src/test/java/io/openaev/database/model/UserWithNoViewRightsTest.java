package io.openaev.database.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.context.TenantContext;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The rights of a user that no view describes")
class UserWithNoViewRightsTest {

  private static final String RESOURCE_OF_DEFAULT_GROUP = "resource-of-the-default-tenant-group";
  private static final String RESOURCE_OF_PLATFORM_GROUP = "resource-of-the-platform-group";

  private User user;

  @BeforeEach
  void aUserInAGroupOfTheDefaultTenantAndInAPlatformGroup() {
    Group defaultTenantGroup = group(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    defaultTenantGroup.setRoles(
        List.of(role(Capability.ACCESS_ASSESSMENT), role(Capability.BYPASS)));
    defaultTenantGroup
        .getGrants()
        .add(
            Grant.of(
                Grant.GRANT_TYPE.PLANNER,
                defaultTenantGroup,
                RESOURCE_OF_DEFAULT_GROUP,
                Grant.GRANT_RESOURCE_TYPE.SIMULATION));
    Group platformGroup = group(null);
    platformGroup.setRoles(List.of(role(Capability.ACCESS_PAYLOADS)));
    platformGroup
        .getGrants()
        .add(
            Grant.of(
                Grant.GRANT_TYPE.OBSERVER,
                platformGroup,
                RESOURCE_OF_PLATFORM_GROUP,
                Grant.GRANT_RESOURCE_TYPE.SIMULATION));
    user = new User();
    user.setId("user-with-no-view");
    user.getUnscopedGroups().addAll(List.of(defaultTenantGroup, platformGroup));
    TenantContext.setCurrentTenant(Tenant.DEFAULT_TENANT_UUID);
  }

  @AfterEach
  void clearTheThread() {
    TenantContext.clearCurrentTenant();
  }

  private static Group group(Tenant tenant) {
    Group group = new Group();
    group.setTenant(tenant);
    return group;
  }

  private static Role role(Capability capability) {
    Role role = new Role();
    role.setCapabilities(Set.of(capability));
    return role;
  }

  @Test
  @DisplayName("Its capabilities come from the platform group, not from the tenant of the thread")
  void given_noViewAndAThreadOnTheDefaultTenant_should_answerCapabilitiesOfThePlatformGroup() {
    // Act
    Set<Capability> capabilities = user.getCapabilities();

    // Assert
    assertThat(capabilities)
        .contains(Capability.ACCESS_PAYLOADS)
        .doesNotContain(Capability.ACCESS_ASSESSMENT);
  }

  @Test
  @DisplayName("Its grants come from the platform group, not from the tenant of the thread")
  void given_noViewAndAThreadOnTheDefaultTenant_should_answerGrantsOfThePlatformGroup() {
    // Act
    var grants = user.getGrants();

    // Assert
    assertThat(grants.keySet()).containsExactly(RESOURCE_OF_PLATFORM_GROUP);
  }

  @Test
  @DisplayName("It holds no tenant bypass, whatever the roles of the group of the thread's tenant")
  void given_noViewAndAThreadOnTheDefaultTenant_should_holdNoTenantBypass() {
    // Act + Assert
    assertThat(user.hasTenantBypass()).isFalse();
    assertThat(user.isAdminOrBypass()).isFalse();
  }

  @Test
  @DisplayName("It is a planner and an observer only through the grants of the platform group")
  void given_noViewAndAThreadOnTheDefaultTenant_should_answerFlagsOfThePlatformGroup() {
    // Act + Assert
    assertThat(user.isPlanner()).isFalse();
    assertThat(user.isObserver()).isTrue();
  }
}

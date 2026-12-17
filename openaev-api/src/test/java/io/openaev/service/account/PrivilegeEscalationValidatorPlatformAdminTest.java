package io.openaev.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.service.PermissionService;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

@DisplayName("Write rule on a platform administrator")
class PrivilegeEscalationValidatorPlatformAdminTest {

  // The decision reads the user alone: no collaborator of the service is involved.
  private final PermissionService permissionService =
      Mockito.mock(PermissionService.class, Mockito.CALLS_REAL_METHODS);

  private static User userWithFlag() {
    User user = new User();
    user.setAdmin(true);
    return user;
  }

  private static User userWithGroupCapability(Tenant tenant, Capability capability) {
    Role role = new Role();
    role.setCapabilities(Set.of(capability));
    Group group = new Group();
    group.setTenant(tenant);
    group.setRoles(List.of(role));
    User user = new User();
    user.setGroups(List.of(group));
    return user;
  }

  @Test
  @DisplayName("A user with the admin flag is a platform administrator")
  void given_adminFlag_should_bePlatformAdmin() {
    // Arrange
    User user = userWithFlag();
    // Act
    boolean platformAdmin = permissionService.isPlatformAdministrator(user);
    // Assert
    assertThat(platformAdmin).isTrue();
  }

  @Test
  @DisplayName("A user holding the capability through a platform group is a platform administrator")
  void given_platformGroupCapability_should_bePlatformAdmin() {
    // Arrange
    User user = userWithGroupCapability(null, Capability.BYPASS);
    // Act
    boolean platformAdmin = permissionService.isPlatformAdministrator(user);
    // Assert
    assertThat(platformAdmin).isTrue();
  }

  @Test
  @DisplayName("A user holding the capability through a tenant group is not a platform admin")
  void given_tenantGroupCapability_should_notBePlatformAdmin() {
    // Arrange
    User user = userWithGroupCapability(new Tenant("tenant-1"), Capability.BYPASS);
    // Act
    boolean platformAdmin = permissionService.isPlatformAdministrator(user);
    // Assert
    assertThat(platformAdmin).isFalse();
  }

  @Test
  @DisplayName("A caller who is not a platform administrator does not write a flagged user")
  void given_callerNotPlatformAdmin_should_refuseFlaggedTarget() {
    // Act & Assert
    assertThatThrownBy(
            () ->
                PrivilegeEscalationValidator.assertCanWriteUser(
                    permissionService.isPlatformAdministrator(userWithFlag()), () -> false))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  @DisplayName(
      "A caller who is not a platform administrator does not write a platform group member")
  void given_callerNotPlatformAdmin_should_refusePlatformGroupTarget() {
    // Arrange
    User target = userWithGroupCapability(null, Capability.BYPASS);
    // Act & Assert
    assertThatThrownBy(
            () ->
                PrivilegeEscalationValidator.assertCanWriteUser(
                    permissionService.isPlatformAdministrator(target), () -> false))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  @DisplayName("A platform administrator writes a platform administrator")
  void given_callerPlatformAdmin_should_allowPlatformAdminTarget() {
    // Act & Assert
    assertThatCode(
            () ->
                PrivilegeEscalationValidator.assertCanWriteUser(
                    permissionService.isPlatformAdministrator(userWithFlag()), () -> true))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("Any caller writes a user who is not a platform administrator")
  void given_targetNotPlatformAdmin_should_allowAndNotReadTheCaller() {
    // Arrange
    AtomicInteger callerReads = new AtomicInteger();
    User target = userWithGroupCapability(new Tenant("tenant-1"), Capability.BYPASS);
    // Act & Assert
    assertThatCode(
            () ->
                PrivilegeEscalationValidator.assertCanWriteUser(
                    permissionService.isPlatformAdministrator(target),
                    () -> {
                      callerReads.incrementAndGet();
                      return false;
                    }))
        .doesNotThrowAnyException();
    assertThat(callerReads).as("the caller is read only for a platform administrator").hasValue(0);
  }
}

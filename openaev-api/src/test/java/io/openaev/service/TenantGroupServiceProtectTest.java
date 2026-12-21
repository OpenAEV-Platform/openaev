package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Group;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.fixtures.TenantGroupFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit tests of {@link TenantGroupService#protect}. */
@ExtendWith(MockitoExtension.class)
@DisplayName("TenantGroupService protect")
class TenantGroupServiceProtectTest {

  private static final String TENANT_ID = "tenant-a";

  @Mock private GroupRepository groupRepository;
  @InjectMocks private TenantGroupService tenantGroupService;

  private static Group groupOf(String tenantId) {
    Group group = TenantGroupFixture.getGroup("Admin");
    if (tenantId != null) {
      group.setTenant(new Tenant(tenantId));
    }
    return group;
  }

  @Nested
  @DisplayName("Group of the tenant")
  class GroupOfTheTenant {

    @Test
    @DisplayName("Given an unprotected group, should flag and save it")
    void given_unprotectedGroup_should_flagAndSaveIt() {
      // Arrange
      Group group = groupOf(TENANT_ID);
      when(groupRepository.save(group)).thenReturn(group);

      // Act
      Group result = tenantGroupService.protect(TENANT_ID, group);

      // Assert
      assertThat(result.isProtectedGroup()).isTrue();
      verify(groupRepository).save(group);
    }

    @Test
    @DisplayName("Given an already protected group, should return it without saving")
    void given_alreadyProtectedGroup_should_returnItWithoutSaving() {
      // Arrange
      Group group = groupOf(TENANT_ID);
      group.setProtectedGroup(true);

      // Act
      Group result = tenantGroupService.protect(TENANT_ID, group);

      // Assert
      assertThat(result).isSameAs(group);
      verify(groupRepository, never()).save(any());
    }
  }

  @Nested
  @DisplayName("Group outside the tenant")
  class GroupOutsideTheTenant {

    @Test
    @DisplayName("Given a group of another tenant, should refuse it")
    void given_groupOfAnotherTenant_should_refuseIt() {
      // Arrange
      Group group = groupOf("tenant-b");

      // Act & Assert
      assertThatThrownBy(() -> tenantGroupService.protect(TENANT_ID, group))
          .isInstanceOf(IllegalArgumentException.class);
      assertThat(group.isProtectedGroup()).isFalse();
      verify(groupRepository, never()).save(any());
    }

    @Test
    @DisplayName("Given a platform group, should refuse it")
    void given_platformGroup_should_refuseIt() {
      // Arrange
      Group group = groupOf(null);

      // Act & Assert
      assertThatThrownBy(() -> tenantGroupService.protect(TENANT_ID, group))
          .isInstanceOf(IllegalArgumentException.class);
      verify(groupRepository, never()).save(any());
    }
  }
}

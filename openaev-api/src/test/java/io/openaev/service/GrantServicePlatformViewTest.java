package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A grant check on a view of platform rights counts the grants held through a platform group, and
 * only those: the view holds no tenant, so a group of a tenant the caller belongs to grants
 * nothing. A view in a tenant counts that tenant's groups next to the platform ones.
 */
@Transactional
@WithMockUser
@DisplayName("A grant check on a view of platform rights")
class GrantServicePlatformViewTest extends IntegrationTest {

  @Autowired private GrantService grantService;
  @Autowired private PermissionService permissionService;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private GrantComposer grantComposer;

  private String tenantA;
  private String tenantB;
  private User caller;

  @BeforeEach
  void callerOfTenantsAAndB() throws Exception {
    tenantGroupComposer.reset();
    platformGroupComposer.reset();
    grantComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("grant-platform-view-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("grant-platform-view-b").getId();
    caller = testUserHolder.get();
  }

  @Nested
  @DisplayName("Given a grant held through a platform group")
  class PlatformGroupGrant {

    @Test
    @DisplayName("should count on the platform view")
    void given_platformGroupGrant_should_countOnPlatformView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(null, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.platformRightsOf(caller));

      // Assert
      assertThat(granted).isTrue();
    }

    @Test
    @DisplayName("should count on the view in a tenant too")
    void given_platformGroupGrant_should_countOnTenantView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(null, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.rightsIn(caller, tenantA));

      // Assert
      assertThat(granted).isTrue();
    }
  }

  @Nested
  @DisplayName("Given a grant held through a group of a tenant the caller belongs to")
  class TenantGroupGrant {

    @Test
    @DisplayName("should not count on the platform view")
    void given_tenantGroupGrant_should_notCountOnPlatformView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(tenantA, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.platformRightsOf(caller));

      // Assert
      assertThat(granted).isFalse();
    }

    @Test
    @DisplayName("should count on the view in that tenant")
    void given_tenantGroupGrant_should_countOnTenantView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(tenantA, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.rightsIn(caller, tenantA));

      // Assert
      assertThat(granted).isTrue();
    }
  }

  @Nested
  @DisplayName("Given a grant held through a group of another tenant the caller belongs to")
  class OtherTenantGroupGrant {

    @Test
    @DisplayName("should not count on the view in tenant A")
    void given_otherTenantGroupGrant_should_notCountOnTenantAView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(tenantB, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.rightsIn(caller, tenantA));

      // Assert
      assertThat(granted).isFalse();
    }

    @Test
    @DisplayName("should count on the view in tenant B")
    void given_otherTenantGroupGrant_should_countOnTenantBView() {
      // Arrange
      String resourceId = UUID.randomUUID().toString();
      groupWithGrant(tenantB, resourceId);

      // Act
      scopeToTenantA();
      boolean granted =
          grantService.hasReadGrant(resourceId, permissionService.rightsIn(caller, tenantB));

      // Assert
      assertThat(granted).isTrue();
    }
  }

  /** Scopes the test transaction to tenant A, with no tenant on the thread. */
  private void scopeToTenantA() {
    TenantContext.clearCurrentTenant();
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenantA);
  }

  /**
   * A group of the tenant, or a platform one when {@code tenantId} is null, whose only member is
   * the caller, holding one grant on the resource.
   */
  private void groupWithGrant(String tenantId, String resourceId) {
    String name = "grant-platform-view-" + UUID.randomUUID();
    Grant grant =
        GrantFixture.getGrant(
            resourceId, Grant.GRANT_RESOURCE_TYPE.SCENARIO, Grant.GRANT_TYPE.OBSERVER, null);
    if (tenantId == null) {
      Group group = PlatformGroupFixture.getPlatformGroup(name);
      group.setUsers(new ArrayList<>(List.of(caller)));
      grant.setGroup(group);
      group.getGrants().add(grant);
      platformGroupComposer.forPlatformGroup(group).persist();
      grantComposer.forGrant(grant).persist();
    } else {
      Group group = TenantGroupFixture.getGroup(name);
      group.setUsers(new ArrayList<>(List.of(caller)));
      TenantGroupComposer.Composer composer =
          tenantGroupComposer.forGroup(group).withGrant(grantComposer.forGrant(grant));
      // The composer writes the group in the tenant on the thread.
      TenantContext.setCurrentTenant(tenantId);
      try {
        composer.persist();
      } finally {
        TenantContext.clearCurrentTenant();
      }
    }
    entityManager.flush();
    entityManager.clear();
  }
}

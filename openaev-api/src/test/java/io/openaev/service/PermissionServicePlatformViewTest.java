package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.User;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A view of platform rights holds no tenant, so it has no roles of a tenant to describe: the user
 * is given back as it is, by {@code describedIn} and by {@code describedInDefaultTenant}.
 */
@Transactional
@WithMockUser
@DisplayName("The roles of a tenant described for a view of platform rights")
class PermissionServicePlatformViewTest extends IntegrationTest {

  @Autowired private PermissionService permissionService;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private User platformView;

  @BeforeEach
  void platformViewOfAMemberOfTenantA() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("permission-platform-view-a").getId();
    platformView = permissionService.platformRightsOf(testUserHolder.get());
    TenantContext.clearCurrentTenant();
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenantA);
  }

  @Nested
  @DisplayName("Given a transaction scoped to a tenant of the caller")
  class ScopedTransaction {

    @Test
    @DisplayName("describedInDefaultTenant should give the view back, not describe a tenant")
    void given_platformView_should_beGivenBackByDescribedInDefaultTenant() {
      // Act
      User result = permissionService.describedInDefaultTenant(platformView);

      // Assert
      assertThat(result).isSameAs(platformView);
    }

    @Test
    @DisplayName("describedIn should give the view back, not describe a tenant")
    void given_platformView_should_beGivenBackByDescribedIn() {
      // Act
      User result = permissionService.describedIn(platformView, TxCtx.forTenant(tenantA), tenantA);

      // Assert
      assertThat(result).isSameAs(platformView);
    }
  }
}

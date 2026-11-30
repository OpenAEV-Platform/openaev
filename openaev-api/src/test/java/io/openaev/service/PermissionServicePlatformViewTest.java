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
 * A view of platform rights holds no tenant, so it is a member of none and has no ambient roles to
 * describe: the user is given back as it is, on both overloads of {@code withRolesInAmbientTenant}.
 */
@Transactional
@WithMockUser
@DisplayName("The ambient roles of a view of platform rights")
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
    @DisplayName("withRolesInAmbientTenant(user) should give the view back, not describe a tenant")
    void given_platformView_should_beGivenBackBySingleArgumentOverload() {
      // Act
      User result = permissionService.withRolesInAmbientTenant(platformView);

      // Assert
      assertThat(result).isSameAs(platformView);
    }

    @Test
    @DisplayName(
        "withRolesInAmbientTenant(user, ctx) should give the view back, not describe a tenant")
    void given_platformView_should_beGivenBackByContextOverload() {
      // Act
      User result =
          permissionService.withRolesInAmbientTenant(platformView, TxCtx.forTenant(tenantA));

      // Assert
      assertThat(result).isSameAs(platformView);
    }
  }
}

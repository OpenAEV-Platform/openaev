package io.openaev.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import jakarta.persistence.FlushModeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A request scoped to several tenants creates the managers it has not cached yet while it lists
 * connectors. Each creation works in the tenant of its manager, then leaves the scope of the
 * request's transaction as it found it, so the reads that follow see every tenant.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Manager creation in a transaction scoped to several tenants")
class ManagerCreationScopeTest extends IntegrationTest {

  @Autowired private ManagerFactory managerFactory;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @Test
  @DisplayName("given uncached managers, should leave the tenant and marking scopes as they were")
  void given_uncachedManagers_should_leaveTheScopesOfTheTransactionAsTheyWere() throws Exception {
    // Arrange
    String tenantA = tenantHelper.createTenantWithCurrentUser("manager-scope-a").getId();
    String tenantB = tenantHelper.createTenantWithCurrentUser("manager-scope-b").getId();
    managerFactory.deleteDependencyForTenant(tenantA);
    managerFactory.deleteDependencyForTenant(tenantB);
    String scope = tenantA + "," + tenantB;
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, scope);
    String markingsBefore = setting("app.current_markings");

    // Act
    managerFactory.getManager(tenantA);
    managerFactory.getManager(tenantB);

    // Assert
    assertThat(setting("app.current_tenants")).as("the tenant scope").isEqualTo(scope);
    assertThat(setting("app.current_markings")).as("the marking scope").isEqualTo(markingsBefore);
  }

  private String setting(String name) {
    return (String)
        entityManager
            .createNativeQuery("SELECT coalesce(current_setting(:name, true), '')")
            .setFlushMode(FlushModeType.COMMIT)
            .setParameter("name", name)
            .getSingleResult();
  }
}

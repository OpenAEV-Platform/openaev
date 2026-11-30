package io.openaev.notification.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A notification recipient reads an object with the rights it holds in the tenant of the trigger,
 * on the real database: the engine thread carries no tenant, so the ambient tenant is the default
 * one while the trigger and the object are of tenant B.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Rights of a notification recipient in the tenant of the trigger")
class NotificationRecipientRightsTenantTest extends IntegrationTest {

  @Autowired private NotificationRecipientFilter filter;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;

  private String tenantB;
  private String endpointOfB;

  @BeforeEach
  void setUp() throws Exception {
    endpointComposer.reset();
    tenantB = tenantHelper.createTenantWithCurrentUser("notification-rights-b").getId();
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setTenant(new Tenant(tenantB));
    endpointOfB = endpointComposer.forEndpoint(endpoint).persist().get().getId();
    entityManager.flush();
  }

  @AfterEach
  void clearAmbientTenant() {
    TenantContext.clearCurrentTenant();
  }

  @Nested
  @DisplayName("A recipient reading an asset of B")
  class AssetOfB {

    @Test
    @DisplayName("given the asset right only in B should read it")
    void given_assetRightOnlyInB_should_readIt() {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(tenantB, Set.of(Capability.ACCESS_ASSETS));
      onEngineThreadOfB();

      // Act
      boolean read =
          filter.canRead(
              tenantB,
              testUserHolder.get().getId(),
              NotificationResourceCatalog.ASSET,
              endpointOfB);

      // Assert
      assertThat(read).isTrue();
    }

    @Test
    @DisplayName("given the asset right only in the default tenant should not read it")
    void given_assetRightOnlyInDefaultTenant_should_notReadIt() {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(
          Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_ASSETS));
      onEngineThreadOfB();

      // Act
      boolean read =
          filter.canRead(
              tenantB,
              testUserHolder.get().getId(),
              NotificationResourceCatalog.ASSET,
              endpointOfB);

      // Assert
      assertThat(read).isFalse();
    }
  }

  /**
   * The engine's transaction is scoped to the tenant of the trigger, and its thread carries no
   * tenant, so the ambient tenant falls back to the default one.
   */
  private void onEngineThreadOfB() {
    entityManager.flush();
    entityManager.clear();
    TenantContext.clearCurrentTenant();
    assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenantB);
  }
}

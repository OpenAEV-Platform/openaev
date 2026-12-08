package io.openaev.database.audit;

import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createDefaultConnectorInstance;
import static io.openaev.utils.fixtures.CredentialSecretReferenceFixture.getUsernamePasswordReference;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.database.model.CatalogConnector;
import io.openaev.database.model.ConnectorInstancePersisted;
import io.openaev.database.model.CredentialSecretReference;
import io.openaev.database.model.UsernamePasswordSecret;
import io.openaev.utils.fixtures.CatalogConnectorFixture;
import io.openaev.utils.fixtures.composers.CatalogConnectorComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A secret, a secret reference and a connector instance are attributed by their creator. Nothing
 * fills a missing tenant: a creator that omits it gets a refusal from the database.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A row saved without a tenant is refused")
class ExplicitTenantAttributionConnectorsTest extends IntegrationTest {

  private static final String NULL_TENANT_REFUSED = "null value in column \"tenant_id\"";

  @Autowired private EntityManager entityManager;
  @Autowired private CatalogConnectorComposer catalogConnectorComposer;

  private void persistAndFlush(Object entity) {
    entityManager.persist(entity);
    entityManager.flush();
  }

  @Nested
  @DisplayName("secrets family")
  class SecretsFamily {

    @Test
    @DisplayName("given a secret without tenant, should refuse the insert")
    void given_secretWithoutTenant_should_refuseTheInsert() {
      // Arrange
      UsernamePasswordSecret secret = new UsernamePasswordSecret();
      secret.setUsername("user");
      secret.setPassword("password");

      // Act & Assert
      assertThatThrownBy(() -> persistAndFlush(secret)).hasMessageContaining(NULL_TENANT_REFUSED);
    }

    @Test
    @DisplayName("given a secret reference without tenant, should refuse the insert")
    void given_secretReferenceWithoutTenant_should_refuseTheInsert() {
      // Arrange
      CredentialSecretReference reference = getUsernamePasswordReference();

      // Act & Assert
      assertThatThrownBy(() -> persistAndFlush(reference))
          .hasMessageContaining(NULL_TENANT_REFUSED);
    }
  }

  @Nested
  @DisplayName("connector instances")
  class ConnectorInstances {

    @Test
    @DisplayName("given a connector instance without tenant, should refuse the insert")
    void given_connectorInstanceWithoutTenant_should_refuseTheInsert() {
      // Arrange
      CatalogConnector catalogConnector =
          catalogConnectorComposer
              .forCatalogConnector(
                  CatalogConnectorFixture.createDefaultCatalogConnectorManagedByXtmComposer(
                      "explicit-tenant-attribution"))
              .persist()
              .get();
      ConnectorInstancePersisted instance = createDefaultConnectorInstance();
      instance.setTenant(null);
      instance.setCatalogConnector(catalogConnector);

      // Act & Assert
      assertThatThrownBy(() -> persistAndFlush(instance)).hasMessageContaining(NULL_TENANT_REFUSED);
    }
  }
}

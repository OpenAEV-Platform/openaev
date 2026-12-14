package io.openaev.processor.core;

import static io.openaev.service.account.AbstractPrivilegeService.getUUIDFromName;
import static io.openaev.service.catalog_connectors.CatalogConnectorIngestionService.OPENAEV_KEY_TOKEN;
import static io.openaev.utils.fixtures.CatalogConnectorFixture.createDefaultCatalogConnectorManagedByXtmComposer;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createConnectorInstanceConfiguration;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createDefaultConnectorInstance;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.service.TenantRoleService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.account.CatalogConnectorPrivilegeService;
import io.openaev.service.account.ReservedServiceAccount;
import io.openaev.service.account.WellKnownAccess;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.composers.CatalogConnectorComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceConfigurationComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Sync agent and catalog connectors roles migration tests")
class V20261210_Sync_Agent_Catalog_connector_capaTest extends IntegrationTest {

  private static final WellKnownAccess AGENT = ReservedServiceAccount.AGENT.access();
  private static final WellKnownAccess CATALOG = ReservedServiceAccount.CATALOG_CONNECTOR.access();

  @Autowired private V20261210_Sync_Agent_Catalog_connector_capa migration;
  @Autowired private AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  @Autowired private CatalogConnectorPrivilegeService catalogConnectorPrivilegeService;
  @Autowired private TenantRoleService tenantRoleService;
  @Autowired private CatalogConnectorComposer catalogConnectorComposer;
  @Autowired private ConnectorInstanceComposer connectorInstanceComposer;
  @Autowired private ConnectorInstanceConfigurationComposer configurationComposer;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private EntityManager entityManager;

  @BeforeEach
  void setUp() {
    catalogConnectorComposer.reset();
    connectorInstanceComposer.reset();
    configurationComposer.reset();
  }

  private void givenDeployedConnector(String tenantId) throws Exception {
    String token =
        catalogConnectorPrivilegeService.getOrCreateToken(TxCtx.forTenant(tenantId), tenantId);
    connectorInstanceComposer
        .forConnectorInstance(createDefaultConnectorInstance(tenantId))
        .withCatalogConnector(
            catalogConnectorComposer.forCatalogConnector(
                createDefaultCatalogConnectorManagedByXtmComposer(
                    "Deployed injector " + UUID.randomUUID())))
        .withConnectorInstanceConfiguration(
            configurationComposer.forConnectorInstanceConfiguration(
                createConnectorInstanceConfiguration(OPENAEV_KEY_TOKEN, token)))
        .persist();
  }

  private void givenRoleWithoutResolveInjectDocument(WellKnownAccess access, String tenantId) {
    Set<Capability> capabilities = EnumSet.copyOf(access.capabilities());
    capabilities.remove(Capability.RESOLVE_INJECT_DOCUMENT);
    tenantRoleService.updateRoleInternal(
        roleId(access, tenantId),
        access.roleName(),
        access.roleDescription(),
        capabilities,
        tenantId);
    entityManager.flush();
    entityManager.clear();
  }

  private String roleId(WellKnownAccess access, String tenantId) {
    return getUUIDFromName(access.roleId(), tenantId);
  }

  private Optional<Role> role(WellKnownAccess access, String tenantId) {
    return tenantRoleService.findByIdAndTenant(roleId(access, tenantId), tenantId);
  }

  @Test
  @DisplayName("Gives the agent and catalog connectors roles the right to resolve inject documents")
  void given_rolesWithoutResolveInjectDocument_should_addIt() throws Exception {
    // Arrange
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    agentServiceAccountPrivilegeService.ensurePrivilegedUserExists(
        TxCtx.forTenant(tenantId), tenantId);
    givenDeployedConnector(tenantId);
    givenRoleWithoutResolveInjectDocument(AGENT, tenantId);
    givenRoleWithoutResolveInjectDocument(CATALOG, tenantId);

    // Act
    migration.doMigrate(new Tenant(tenantId));

    // Assert
    entityManager.flush();
    entityManager.clear();
    assertThat(role(AGENT, tenantId).orElseThrow().getCapabilities())
        .contains(Capability.RESOLVE_INJECT_DOCUMENT);
    assertThat(role(CATALOG, tenantId).orElseThrow().getCapabilities())
        .contains(Capability.RESOLVE_INJECT_DOCUMENT);
  }

  @Test
  @DisplayName("Creates no catalog connectors role in a tenant without connector deployed")
  void given_tenantWithoutConnector_should_notCreateCatalogConnectorsRole()
      throws DependenciesManagerException {
    // Arrange
    Tenant tenantWithoutConnector = tenantIsolationHelper.createTenant("Without connectors");

    // Act
    boolean migrated = migration.doMigrate(tenantWithoutConnector);

    // Assert
    assertThat(migrated).isTrue();
    assertThat(role(CATALOG, tenantWithoutConnector.getId())).isEmpty();
    assertThat(role(AGENT, tenantWithoutConnector.getId())).isPresent();
  }
}

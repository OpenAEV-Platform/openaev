package io.openaev.processor.core;

import io.openaev.database.model.Tenant;
import io.openaev.service.DataPackService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.account.CatalogConnectorPrivilegeService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import org.springframework.stereotype.Component;

/**
 * Gives the agent and catalog connector roles of the existing tenants the capabilities added since:
 * these roles are otherwise synced only when the account is provisioned again.
 */
@Component
public class V20261210_Sync_Agent_Catalog_connector_capa extends RuntimeMigration {

  private final AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  private final ConnectorInstanceService connectorInstanceService;
  private final CatalogConnectorPrivilegeService catalogConnectorPrivilegeService;

  public V20261210_Sync_Agent_Catalog_connector_capa(
      DataPackService dataPackService,
      AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService,
      ConnectorInstanceService connectorInstanceService,
      CatalogConnectorPrivilegeService catalogConnectorPrivilegeService) {
    super(dataPackService);
    this.agentServiceAccountPrivilegeService = agentServiceAccountPrivilegeService;
    this.connectorInstanceService = connectorInstanceService;
    this.catalogConnectorPrivilegeService = catalogConnectorPrivilegeService;
  }

  @Override
  protected boolean doMigrate(Tenant tenant) {
    agentServiceAccountPrivilegeService.syncRole(tenant.getId());
    if (!connectorInstanceService.findOpenAevTokenConfigurations(tenant.getId()).isEmpty()) {
      // without a deployed connector, the role is created at the first deployment
      catalogConnectorPrivilegeService.syncRole(tenant.getId());
    }
    return true;
  }
}

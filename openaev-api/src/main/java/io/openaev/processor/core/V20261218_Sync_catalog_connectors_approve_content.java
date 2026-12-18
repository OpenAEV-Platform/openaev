package io.openaev.processor.core;

import io.openaev.database.model.Tenant;
import io.openaev.service.DataPackService;
import io.openaev.service.account.CatalogConnectorPrivilegeService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import org.springframework.stereotype.Component;

/**
 * Gives "Approve content" to the catalog connector role of the tenants that already deployed
 * connectors from the catalog: collector content is approved automatically, so the account must
 * hold the capability. The role is otherwise synced only at the next deployment.
 */
@Component
public class V20261218_Sync_catalog_connectors_approve_content extends RuntimeMigration {

  private final ConnectorInstanceService connectorInstanceService;
  private final CatalogConnectorPrivilegeService catalogConnectorPrivilegeService;

  public V20261218_Sync_catalog_connectors_approve_content(
      DataPackService dataPackService,
      ConnectorInstanceService connectorInstanceService,
      CatalogConnectorPrivilegeService catalogConnectorPrivilegeService) {
    super(dataPackService);
    this.connectorInstanceService = connectorInstanceService;
    this.catalogConnectorPrivilegeService = catalogConnectorPrivilegeService;
  }

  @Override
  protected boolean doMigrate(Tenant tenant) {
    if (connectorInstanceService.findOpenAevTokenConfigurations(tenant.getId()).isEmpty()) {
      return true; // nothing deployed from the catalog: the role is created at the first deployment
    }
    catalogConnectorPrivilegeService.syncRole(tenant.getId());
    return true;
  }
}

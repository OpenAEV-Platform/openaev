package io.openaev.integration.impl.collectors.expiration_manager;

import io.openaev.collectors.expectations_expiration_manager.service.ExpirationManagerTenants;
import io.openaev.database.model.ConnectorInstance;
import io.openaev.integration.ComponentRequestEngine;
import io.openaev.integration.Integration;
import io.openaev.service.connector_instances.ConnectorInstanceService;

/** Starts and stops the tenant in {@code ExpectationsExpirationJob}, which does the expiration. */
public class ExpirationManagerIntegration extends Integration {
  private final ExpirationManagerTenants expirationManagerTenants;

  protected ExpirationManagerIntegration(
      ComponentRequestEngine componentRequestEngine,
      ConnectorInstance connectorInstance,
      ConnectorInstanceService connectorInstanceService,
      String tenantId,
      ExpirationManagerTenants expirationManagerTenants) {
    super(componentRequestEngine, connectorInstance, connectorInstanceService, tenantId);
    this.expirationManagerTenants = expirationManagerTenants;
  }

  @Override
  protected void innerStart() {
    expirationManagerTenants.enroll(this.getTenantId());
  }

  @Override
  protected void refresh() throws Exception {
    // Nothing to refresh from DB
  }

  @Override
  protected void innerStop() {
    expirationManagerTenants.withdraw(this.getTenantId());
  }
}

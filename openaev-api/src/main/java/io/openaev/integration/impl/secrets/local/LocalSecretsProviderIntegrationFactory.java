package io.openaev.integration.impl.secrets.local;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.database.model.ConnectorInstance;
import io.openaev.database.model.ConnectorType;
import io.openaev.integration.BuiltinIntegrationFactory;
import io.openaev.integration.ComponentRequestEngine;
import io.openaev.integration.Integration;
import io.openaev.secrets.provider.SecretsProviderType;
import io.openaev.secrets.provider.impl.handlers.SecretHandlerResolver;
import io.openaev.secrets.service.SecretReferenceService;
import io.openaev.secrets.service.SecretService;
import io.openaev.service.FileService;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import java.io.InputStream;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class LocalSecretsProviderIntegrationFactory extends BuiltinIntegrationFactory {
  private final ComponentRequestEngine componentRequestEngine;
  private final SecretService secretService;
  private final SecretReferenceService secretReferenceService;
  private final FileService fileService;
  private final SecretHandlerResolver secretHandlerResolver;

  public LocalSecretsProviderIntegrationFactory(
      ConnectorInstanceService connectorInstanceService,
      CatalogConnectorService catalogConnectorService,
      ComponentRequestEngine componentRequestEngine,
      HttpClientFactory httpClientFactory,
      SecretService secretService,
      SecretReferenceService secretReferenceService,
      FileService fileService,
      SecretHandlerResolver secretHandlerResolver) {
    super(connectorInstanceService, catalogConnectorService, httpClientFactory);
    this.componentRequestEngine = componentRequestEngine;
    this.secretService = secretService;
    this.secretReferenceService = secretReferenceService;
    this.fileService = fileService;
    this.secretHandlerResolver = secretHandlerResolver;
  }

  @Override
  protected final String getClassName() {
    return LocalSecretsProviderIntegrationFactory.class.getCanonicalName();
  }

  @Override
  protected void runMigrations(String tenantId) throws Exception {
    // noop
  }

  @Override
  protected void insertCatalogEntry() throws Exception {
    // noop
  }

  @Override
  public List<ConnectorInstance> findRelatedInstances(String tenantId) {
    return List.of(
        connectorInstanceService.createAutostartInstance(
            LocalSecretsProviderIntegration.LOCAL_SECRETS_PROVIDER_ID,
            this.getClassName(),
            ConnectorType.SECRETS_PROVIDER));
  }

  @Override
  public Integration spawn(ConnectorInstance instance, String tenantId) {
    return new LocalSecretsProviderIntegration(
        instance,
        connectorInstanceService,
        componentRequestEngine,
        tenantId,
        secretService,
        secretReferenceService,
        secretHandlerResolver);
  }

  @Override
  public void registerConnectorForTenant(String tenantId) throws Exception {
    try (InputStream iconStream =
        getClass().getResourceAsStream("/img/icon-local-secret-provider.png")) {
      if (iconStream == null) {
        log.warn(
            "Local secrets provider icon not found in classpath: /img/icon-local-secret-provider.png");
        return;
      }
      // Best-effort, like the catalog logos: the icon is cosmetic, and this registration runs when
      // the tenant's Manager is created, which may happen at startup (e.g. from a data migration
      // resolving the local provider). An unreachable storage must not prevent the startup.
      try {
        fileService.uploadStream(
            tenantId,
            FileService.SECRETS_PROVIDERS_IMAGES_ICONS_BASE_PATH,
            SecretsProviderType.LOCAL.type + FileService.EXT_PNG,
            iconStream);
      } catch (Exception e) {
        log.warn(
            "Failed to upload the local secrets provider icon for tenant {}: {}",
            tenantId,
            e.getMessage());
      }
    }

    // No-op: LocalSecretsProvider is an in-memory autostart integration with no DB entity
    // (unlike Executor/Injector). The autostart instance is created by findRelatedInstances().
  }
}

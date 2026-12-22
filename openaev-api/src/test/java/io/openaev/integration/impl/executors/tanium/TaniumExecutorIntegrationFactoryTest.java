package io.openaev.integration.impl.executors.tanium;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.executors.ExecutorService;
import io.openaev.integration.ComponentRequestEngine;
import io.openaev.integration.configuration.BaseIntegrationConfigurationBuilder;
import io.openaev.integration.migration.TaniumExecutorConfigurationMigration;
import io.openaev.service.AgentService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.EndpointService;
import io.openaev.service.FileService;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@DisplayName("TaniumExecutorIntegrationFactory")
class TaniumExecutorIntegrationFactoryTest {

  private static final String TENANT_ID = "tenant-id";

  private CatalogConnectorService catalogConnectorService;
  private FileService fileService;
  private TaniumExecutorIntegrationFactory factory;

  @BeforeEach
  void setUp() {
    catalogConnectorService = mock(CatalogConnectorService.class);
    fileService = mock(FileService.class);
    factory =
        new TaniumExecutorIntegrationFactory(
            mock(ConnectorInstanceService.class),
            catalogConnectorService,
            mock(ExecutorService.class),
            mock(ComponentRequestEngine.class),
            mock(TaniumExecutorConfigurationMigration.class),
            mock(AgentService.class),
            mock(EndpointService.class),
            mock(AssetGroupService.class),
            mock(ThreadPoolTaskScheduler.class),
            fileService,
            mock(BaseIntegrationConfigurationBuilder.class),
            mock(HttpClientFactory.class),
            mock(OpenAEVConfig.class),
            mock(TenantScopedTransaction.class));
    when(catalogConnectorService.findByFactoryClassName(anyString())).thenReturn(Optional.empty());
  }

  @Nested
  @DisplayName("Catalog entry creation")
  class CatalogEntryCreation {

    @Test
    @DisplayName("given an unreachable storage should still persist the catalog entry")
    void given_unreachableStorage_should_stillPersistCatalogEntry() throws Exception {
      // Arrange
      doThrow(new IOException("unexpected end of stream"))
          .when(fileService)
          .uploadCatalogLogo(anyString(), anyString(), any(InputStream.class));

      // Act and assert
      assertThatCode(() -> factory.initialise(TENANT_ID)).doesNotThrowAnyException();
      verify(catalogConnectorService).saveAll(anyList());
    }

    @Test
    @DisplayName("given the catalog entry fails to persist should propagate the failure")
    void given_persistFailure_should_propagateTheFailure() {
      // Arrange
      when(catalogConnectorService.saveAll(any())).thenThrow(new RuntimeException("db error"));

      // Act and assert
      assertThatThrownBy(() -> factory.initialise(TENANT_ID))
          .isInstanceOf(RuntimeException.class)
          .hasMessage("db error");
    }
  }
}

package io.openaev.rest.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Collector;
import io.openaev.database.model.CollectorType;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.CollectorTypeRepository;
import io.openaev.database.repository.ConnectorInstanceConfigurationRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.service.FileService;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import io.openaev.utils.mapper.CatalogConnectorMapper;
import io.openaev.utils.mapper.CollectorMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CollectorServiceTest {

  @Mock private CollectorRepository collectorRepository;
  @Mock private CollectorTypeRepository collectorTypeRepository;
  @Mock private ConnectorInstanceConfigurationRepository connectorInstanceConfigurationRepository;
  @Mock private SecurityPlatformRepository securityPlatformRepository;
  @Mock private FileService fileService;
  @Mock private ConnectorInstanceService connectorInstanceService;
  @Mock private CatalogConnectorService catalogConnectorService;
  @Mock private CollectorMapper collectorMapper;
  @Mock private CatalogConnectorMapper catalogConnectorMapper;
  @InjectMocks private CollectorService collectorService;

  @Nested
  @DisplayName("register")
  class Register {

    @Test
    @DisplayName("Given an unreachable storage, register should still persist the collector")
    void given_unreachableStorage_should_stillPersistTheCollector() throws Exception {
      // -------- Arrange --------
      when(collectorRepository.findById(any())).thenReturn(Optional.empty());
      when(collectorRepository.save(any(Collector.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      when(collectorTypeRepository.findByNameAndTenantId(anyString(), anyString()))
          .thenReturn(Optional.of(new CollectorType("openaev_test_collector")));
      when(connectorInstanceService.findPersistedByConnectorId(any(), anyString(), anyString()))
          .thenReturn(Optional.empty());
      doThrow(new IOException("unexpected end of stream"))
          .when(fileService)
          .uploadStream(anyString(), anyString(), anyString(), any());

      // -------- Act --------
      Collector result =
          collectorService.register(
              "tenant-001",
              "coll-storage-failure",
              "openaev_test_collector",
              "TestCollector",
              false,
              60,
              null,
              new ByteArrayInputStream("icon".getBytes()),
              null,
              null);

      // -------- Assert --------
      assertThat(result.getId()).isEqualTo("coll-storage-failure");
      assertThat(result.getTenantId()).isEqualTo("tenant-001");
    }
  }
}

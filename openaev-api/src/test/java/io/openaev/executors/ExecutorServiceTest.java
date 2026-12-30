package io.openaev.executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.openaev.database.model.Executor;
import io.openaev.database.model.Inject;
import io.openaev.database.repository.ConnectorInstanceConfigurationRepository;
import io.openaev.database.repository.ExecutionTraceRepository;
import io.openaev.database.repository.ExecutorRepository;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.service.InjectExecutionCallbackService;
import io.openaev.service.EndpointService;
import io.openaev.service.FileService;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import io.openaev.service.settings.InjectExecutionThresholdService;
import io.openaev.utils.mapper.CatalogConnectorMapper;
import io.openaev.utils.mapper.ExecutorMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

@ExtendWith(MockitoExtension.class)
class ExecutorServiceTest {

  @Mock private ExecutorRepository executorRepository;
  @Mock private ConnectorInstanceConfigurationRepository connectorInstanceConfigurationRepository;
  @Mock private ExecutionTraceRepository executionTraceRepository;
  @Mock private FileService fileService;
  @Mock private CatalogConnectorService catalogConnectorService;
  @Mock private ConnectorInstanceService connectorInstanceService;
  @Mock private ExecutorMapper executorMapper;
  @Mock private CatalogConnectorMapper catalogConnectorMapper;
  @Mock private EndpointService endpointService;
  @Mock private InjectExecutionThresholdService injectExecutionThresholdService;

  @Mock
  private ObjectProvider<InjectExecutionCallbackService> injectExecutionCallbackServiceProvider;

  @Mock private InjectExecutionCallbackService injectExecutionCallbackService;
  @InjectMocks private ExecutorService executorService;

  @Nested
  @DisplayName("register - Composite join fix (executor_id + tenant_id)")
  class Register {

    @Test
    @DisplayName(
        "Given new executor, register should set tenantId so @JoinColumnsOrFormulas resolves correctly")
    void given_newExecutor_should_setTenantIdForCompositeJoinResolution() throws Exception {
      // -------- Arrange --------
      when(executorRepository.findByExecutorId("exec-new")).thenReturn(Optional.empty());
      when(executorRepository.save(any(Executor.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      // -------- Act --------
      Executor result =
          executorService.register(
              "tenant-001",
              "exec-new",
              "openaev_paloaltocortex_executor",
              "PaloAltoCortex",
              "https://docs.example.com",
              "#00CC66",
              null,
              null,
              new String[] {"Linux", "Windows"});

      // -------- Assert --------
      assertThat(result.getTenantId())
          .as("Executor tenant ID should match current tenant")
          .isEqualTo("tenant-001");
      assertThat(result.getTenantId())
          .as(
              "Executor.tenantId (read-only field) must be set explicitly for "
                  + "@JoinColumnsOrFormulas composite join resolution when persisting Agent")
          .isNotNull()
          .isEqualTo("tenant-001");
    }

    @Test
    @DisplayName(
        "Given existing executor, register should not overwrite tenant and should update fields")
    void given_existingExecutor_should_updateFieldsWithoutChangingTenant() throws Exception {
      // -------- Arrange --------
      Executor existing = new Executor();
      existing.setId("exec-existing");
      existing.setName("OldName");
      existing.setType("openaev_crowdstrike_executor");
      existing.setTenantId("tenant-001");

      when(executorRepository.findByExecutorId("exec-existing")).thenReturn(Optional.of(existing));
      when(executorRepository.save(any(Executor.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      // -------- Act --------
      Executor result =
          executorService.register(
              "tenant-001",
              "exec-existing",
              "openaev_crowdstrike_executor",
              "NewName",
              "https://docs.example.com",
              "#E12E37",
              null,
              null,
              new String[] {"Windows"});

      // -------- Assert --------
      assertThat(result.getName()).isEqualTo("NewName");
      assertThat(result.getTenantId())
          .as("Existing executor tenantId should remain unchanged")
          .isEqualTo("tenant-001");
    }

    @Test
    @DisplayName("Given new executor, saved entity should have both tenant and tenantId consistent")
    void given_newExecutor_savedEntity_should_haveTenantAndTenantIdConsistent() throws Exception {
      // -------- Arrange --------
      ArgumentCaptor<Executor> captor = ArgumentCaptor.forClass(Executor.class);
      when(executorRepository.findByExecutorId("exec-cap")).thenReturn(Optional.empty());
      when(executorRepository.save(captor.capture()))
          .thenAnswer(invocation -> invocation.getArgument(0));

      // -------- Act --------
      executorService.register(
          "tenant-001",
          "exec-cap",
          "openaev_test_executor",
          "TestExecutor",
          null,
          null,
          null,
          null,
          new String[] {"Linux"});

      // -------- Assert --------
      Executor saved = captor.getValue();
      assertThat(saved.getTenantId())
          .as("tenantId must be set correctly")
          .isNotNull()
          .isEqualTo("tenant-001");
    }

    @Test
    @DisplayName("Given an unreachable storage, register should still persist the executor")
    void given_unreachableStorage_should_stillPersistTheExecutor() throws Exception {
      // -------- Arrange --------
      when(executorRepository.findByExecutorId("exec-storage-failure"))
          .thenReturn(Optional.empty());
      when(executorRepository.save(any(Executor.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      doThrow(new IOException("unexpected end of stream"))
          .when(fileService)
          .uploadStream(anyString(), anyString(), anyString(), any());

      // -------- Act --------
      Executor result =
          executorService.register(
              "tenant-001",
              "exec-storage-failure",
              "openaev_test_executor",
              "TestExecutor",
              null,
              null,
              new ByteArrayInputStream("icon".getBytes()),
              new ByteArrayInputStream("banner".getBytes()),
              new String[] {"Linux"});

      // -------- Assert --------
      assertThat(result.getId()).isEqualTo("exec-storage-failure");
      verify(executorRepository).save(any(Executor.class));
    }
  }

  @Nested
  @DisplayName("remove - tenant-scoped teardown of the owning connector instance")
  class Remove {

    private Executor executorInCurrentTenant(String id) {
      Executor executor = new Executor();
      executor.setId(id);
      executor.setTenantId("tenant-001");
      return executor;
    }

    @Test
    @DisplayName("Given a connector id not visible in the current tenant, nothing is deleted")
    void given_foreignConnectorId_should_notResolveNorDeleteAnyInstance() throws Exception {
      // The id belongs to another tenant: the v2 inspector-scoped lookup sees nothing
      when(executorRepository.findByExecutorId("exec-foreign")).thenReturn(Optional.empty());

      executorService.remove("exec-foreign");

      // The owning-instance resolution must never run for a foreign id - resolving it through
      // the unscoped configuration table is exactly the cross-tenant delete being prevented
      verifyNoInteractions(connectorInstanceConfigurationRepository);
      verifyNoInteractions(connectorInstanceService);
      verify(executorRepository, never()).delete(any());
    }

    @Test
    @DisplayName("Given an owned executor with an owning instance, the instance delete wins")
    void given_ownedExecutorWithInstance_should_deleteInstanceOnly() throws Exception {
      when(executorRepository.findByExecutorId("exec-owned"))
          .thenReturn(Optional.of(executorInCurrentTenant("exec-owned")));
      ConnectorInstanceConfigurationRepository.ConnectorIdsFromDatabase ids =
          mock(ConnectorInstanceConfigurationRepository.ConnectorIdsFromDatabase.class);
      when(ids.getConnectorInstanceId()).thenReturn("instance-1");
      when(connectorInstanceConfigurationRepository.findInstanceAndCatalogIdsByKeyValueAndTenantId(
              "EXECUTOR_ID", "exec-owned", "tenant-001"))
          .thenReturn(ids);

      executorService.remove("exec-owned");

      verify(connectorInstanceService).deleteById("instance-1");
      // The instance delete cascades to the executor row: no direct row delete
      verify(executorRepository, never()).delete(any());
    }

    @Test
    @DisplayName("Given an owned executor without owning instance, the row delete runs")
    void given_ownedExecutorWithoutInstance_should_fallBackToRowDelete() throws Exception {
      Executor executor = executorInCurrentTenant("exec-manual");
      when(executorRepository.findByExecutorId("exec-manual")).thenReturn(Optional.of(executor));
      when(connectorInstanceConfigurationRepository.findInstanceAndCatalogIdsByKeyValueAndTenantId(
              "EXECUTOR_ID", "exec-manual", "tenant-001"))
          .thenReturn(null);

      executorService.remove("exec-manual");

      verify(connectorInstanceService, never()).deleteById(any());
      verify(endpointService).removeSourceTagsForExecutor("exec-manual", "tenant-001");
      verify(executorRepository).deleteByExecutorId("exec-manual");
    }
  }

  @Nested
  @DisplayName("heartbeat - liveness of an executor that runs inside the platform")
  class Heartbeat {

    @Test
    @DisplayName("Given a stale executor, heartbeat moves updated_at to now in its own tenant")
    void given_staleExecutor_should_touchUpdatedAtInItsTenant() {
      Executor executor = new Executor();
      executor.setId("exec-mde");
      executor.setTenantId("tenant-b");
      Instant stale = Instant.now().minus(13, ChronoUnit.DAYS);
      executor.setUpdatedAt(stale);
      Instant before = Instant.now();

      executorService.heartbeat(executor);

      ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
      verify(executorRepository).touchUpdatedAt(eq("exec-mde"), eq("tenant-b"), at.capture());
      assertThat(at.getValue()).isAfterOrEqualTo(before);
      assertThat(executor.getUpdatedAt()).isEqualTo(at.getValue());
      // A liveness signal, not a change: the entity is never saved through the listener path.
      verify(executorRepository, never()).save(any());
    }
  }

  @Nested
  @DisplayName("getSendDeadline - a minute before the inject times out")
  class SendDeadline {

    @Test
    @DisplayName("Given an inject with its own threshold, the deadline follows it")
    void given_injectWithItsOwnThreshold_should_followIt() {
      assertDeadlineAfter(10, 9);
    }

    @Test
    @DisplayName("Given an inject without its own threshold, the deadline follows the platform")
    void given_injectWithoutThreshold_should_followThePlatform() {
      assertDeadlineAfter(null, 119);
    }

    private void assertDeadlineAfter(Integer injectThresholdMinutes, long expectedMinutes) {
      // Arrange
      when(injectExecutionThresholdService.thresholdMinutes()).thenReturn(120);
      Inject inject = new Inject();
      inject.setExecutionThresholdMinutes(injectThresholdMinutes);
      Instant before = Instant.now();

      // Act
      Instant deadline = executorService.getSendDeadline(inject);

      // Assert
      assertThat(deadline)
          .isBetween(
              before.plus(expectedMinutes, ChronoUnit.MINUTES),
              Instant.now().plus(expectedMinutes, ChronoUnit.MINUTES));
    }
  }

  @Nested
  @DisplayName("saveErrorTrace - the agent's execution ends in error")
  class SaveErrorTrace {

    @BeforeEach
    void provideTheCallbackService() {
      when(injectExecutionCallbackServiceProvider.getObject())
          .thenReturn(injectExecutionCallbackService);
    }

    @Test
    @DisplayName("Given a send failure, the agent's execution completes in error with the reason")
    void given_sendFailure_should_completeAgentExecutionInError() throws Exception {
      // Act
      executorService.saveErrorTrace("tenant-001", "inject-1", "agent-1", "Device offline");

      // Assert
      ArgumentCaptor<InjectExecutionInput> input =
          ArgumentCaptor.forClass(InjectExecutionInput.class);
      verify(injectExecutionCallbackService)
          .recordPlatformCallback(eq("tenant-001"), eq("inject-1"), eq("agent-1"), input.capture());
      assertThat(input.getValue().getStatus()).isEqualTo("ERROR");
      assertThat(input.getValue().getAction()).isEqualTo(InjectExecutionAction.complete);
      assertThat(input.getValue().getMessage()).isEqualTo("Device offline");
    }

    @Test
    @DisplayName("Given a busy device, a waiting trace is saved without ending the agent")
    void given_busyDevice_should_saveInfoTraceWithoutEndingTheAgent() throws Exception {
      // Act
      executorService.saveWaitingTrace("tenant-001", "inject-1", "agent-1", "Waiting");

      // Assert
      ArgumentCaptor<InjectExecutionInput> input =
          ArgumentCaptor.forClass(InjectExecutionInput.class);
      verify(injectExecutionCallbackService)
          .recordPlatformCallback(eq("tenant-001"), eq("inject-1"), eq("agent-1"), input.capture());
      assertThat(input.getValue().getStatus()).isEqualTo("INFO");
      assertThat(input.getValue().getAction()).isEqualTo(InjectExecutionAction.data);
      assertThat(input.getValue().getMessage()).isEqualTo("Waiting");
    }

    @Test
    @DisplayName("Given the report itself fails, the failure is thrown so the caller tries again")
    void given_reportFails_should_throw() throws Exception {
      // Arrange
      doThrow(new IOException("down"))
          .when(injectExecutionCallbackService)
          .recordPlatformCallback(any(), any(), any(), any());

      // Act & Assert
      assertThatThrownBy(
              () ->
                  executorService.saveErrorTrace(
                      "tenant-001", "inject-1", "agent-1", "Device offline"))
          .isInstanceOf(UncheckedIOException.class);
    }
  }
}

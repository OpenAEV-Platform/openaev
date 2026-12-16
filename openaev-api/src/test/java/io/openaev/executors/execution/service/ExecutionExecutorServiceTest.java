package io.openaev.executors.execution.service;

import static io.openaev.integration.impl.executors.caldera.CalderaExecutorIntegration.CALDERA_EXECUTOR_TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.openaev.aop.audit_log.AuditEvent;
import io.openaev.aop.audit_log.AuditEventOrigin;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.database.model.*;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.database.repository.ConnectorInstanceConfigurationRepository;
import io.openaev.database.repository.ConnectorInstanceRepository;
import io.openaev.database.repository.ExecutionTraceRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.execution.ExecutionExecutorException;
import io.openaev.execution.ExecutionExecutorService;
import io.openaev.executors.ExecutorContextService;
import io.openaev.executors.utils.ExecutorUtils;
import io.openaev.integration.Manager;
import io.openaev.integration.ManagerFactory;
import io.openaev.rest.inject.output.AgentsAndAssetsAgentless;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.inject.service.ResolvedAssetsToExecute;
import io.openaev.service.EndpointService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.fixtures.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class ExecutionExecutorServiceTest {

  // The dispatch's target resolution: its split into agents is stubbed per test on injectService
  private static final ResolvedAssetsToExecute RESOLVED_TARGETS =
      new ResolvedAssetsToExecute(List.of(), Set.of());

  @Mock private InjectService injectService;
  @Mock private ExecutionTraceRepository executionTraceRepository;
  @Mock private InjectStatusRepository injectStatusRepository;
  @Mock private ManagerFactory managerFactory;
  @Mock private ConnectorInstanceConfigurationRepository connectorInstanceConfigurationRepository;
  @Mock private ConnectorInstanceRepository connectorInstanceRepository;
  @Mock private AssetAgentJobRepository assetAgentJobRepository;
  @Mock private io.openaev.service.settings.RuntimeSettingsService runtimeSettingsService;
  @Mock private AgentRepository agentRepository;
  @Mock private EndpointService endpointService;
  @Mock private AuditLogger auditLogger;
  @Mock private ActionMetricCollector actionMetricCollector;

  private ExecutionExecutorService executorService;
  @Mock private AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;

  @BeforeEach
  void setUp() {
    ConnectorInstanceService connectorInstanceService =
        new ConnectorInstanceService(
            null,
            null,
            connectorInstanceRepository,
            connectorInstanceConfigurationRepository,
            null,
            null,
            null,
            null,
            null,
            endpointService,
            null,
            null,
            null);
    executorService =
        new ExecutionExecutorService(
            managerFactory,
            executionTraceRepository,
            injectStatusRepository,
            injectService,
            new ExecutorUtils(assetAgentJobRepository, runtimeSettingsService),
            endpointService,
            connectorInstanceService,
            agentServiceAccountPrivilegeService,
            actionMetricCollector,
            Optional.of(auditLogger));
  }

  @Test
  void test_launchExecutorContext_noAssetException() throws Exception {

    // Init datas
    Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
    Injector injector = InjectorFixture.createDefaultPayloadInjector();
    Map<String, String> executorCommands = new HashMap<>();
    executorCommands.put(
        Endpoint.PLATFORM_TYPE.Windows.name() + "." + Endpoint.PLATFORM_ARCH.x86_64, "x86_64");
    injector.setExecutorCommands(executorCommands);
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setId("0123456789");
    Inject inject =
        InjectFixture.createTechnicalInject(
            InjectorContractFixture.createPayloadInjectorContractWithDefaultDomain(
                injector, payloadCommand),
            "Inject",
            endpoint);
    inject.setStatus(InjectStatusFixture.createPendingInjectStatus());
    when(injectService.toAgentsAndAgentlessAssets(RESOLVED_TARGETS))
        .thenReturn(
            new AgentsAndAssetsAgentless(
                new HashSet<>(),
                new HashSet<>(List.of(endpoint)),
                new HashSet<>(),
                new HashSet<>()));
    // Run method to test
    assertThrows(
        ExecutionExecutorException.class,
        () -> {
          executorService.launchExecutorContext(inject, RESOLVED_TARGETS);
        });
  }

  @Test
  void test_saveAgentlessAssetsTraces_withAgents() {
    // Init datas
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setId("0123456789");
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveAgentlessAssetsTraces(new HashSet<>(Set.of(endpoint)), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    assertEquals(
        ExecutionTraceStatus.ASSET_AGENTLESS, executionTrace.getValue().getFirst().getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, executionTrace.getValue().getFirst().getAction());
    assertEquals(
        "Asset " + endpoint.getName() + " has no agent, unable to launch the inject",
        executionTrace.getValue().getFirst().getMessage());
  }

  @Test
  void test_saveAgentlessAssetsTraces_withoutAgents() {
    // Init datas
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveAgentlessAssetsTraces(new HashSet<>(), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository, never()).saveAll(executionTrace.capture());
  }

  @Test
  void given_assetsWithoutClearance_should_saveAssetLevelNotTargetedTraces() {
    // Arrange
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setId("0123456789");
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Act
    executorService.saveAssetsWithoutClearanceTraces(new HashSet<>(Set.of(endpoint)), injectStatus);
    // Assert
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    ExecutionTrace trace = executionTrace.getValue().getFirst();
    assertEquals(ExecutionTraceStatus.ASSET_CLEARANCE_RESTRICTED, trace.getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, trace.getAction());
    assertEquals(List.of("0123456789"), trace.getIdentifiers());
    assertNull(trace.getAgent());
    assertEquals("Asset not targeted", trace.getMessage());
  }

  @Test
  void given_noAssetWithoutClearance_should_saveNoTrace() {
    // Arrange
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Act
    executorService.saveAssetsWithoutClearanceTraces(new HashSet<>(), injectStatus);
    // Assert
    verify(executionTraceRepository, never()).saveAll(any());
  }

  @Test
  void given_agentsWithoutClearance_should_saveAgentLevelNotTargetedTraces() {
    // Arrange
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setId("0123456789");
    Agent agent = AgentFixture.createDefaultAgentSession();
    agent.setAsset(endpoint);
    endpoint.setAgents(List.of(agent));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Act
    executorService.saveAgentsWithoutClearanceTraces(new HashSet<>(Set.of(agent)), injectStatus);
    // Assert
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    ExecutionTrace trace = executionTrace.getValue().getFirst();
    assertEquals(ExecutionTraceStatus.ASSET_CLEARANCE_RESTRICTED, trace.getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, trace.getAction());
    assertEquals(agent, trace.getAgent());
    assertEquals("Asset not targeted", trace.getMessage());
  }

  @Test
  void given_noAgentWithoutClearance_should_saveNoTrace() {
    // Arrange
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Act
    executorService.saveAgentsWithoutClearanceTraces(new HashSet<>(), injectStatus);
    // Assert
    verify(executionTraceRepository, never()).saveAll(any());
  }

  @Test
  @DisplayName(
      "Given only targets outside the launcher's clearance, launchExecutorContext should trace them"
          + " as not targeted and counting them")
  void given_onlyRestrictedTargets_should_traceThemAsNotTargetedAndExecuteNothing()
      throws Exception {
    // Arrange
    Endpoint endpointRed = EndpointFixture.createEndpoint();
    endpointRed.setId("endpoint-red");
    Agent agentRed = AgentFixture.createDefaultAgentSession();
    agentRed.setAsset(endpointRed);
    endpointRed.setAgents(List.of(agentRed));
    Asset assetRed = new Asset();
    assetRed.setId("asset-red");
    assetRed.setName("asset red");
    Inject inject =
        InjectFixture.createTechnicalInject(
            InjectorContractFixture.createPayloadInjectorContract(
                InjectorFixture.createDefaultPayloadInjector(),
                PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami")),
            "Inject",
            endpointRed);
    inject.setStatus(InjectStatusFixture.createPendingInjectStatus());
    when(injectService.toAgentsAndAgentlessAssets(RESOLVED_TARGETS))
        .thenReturn(
            new AgentsAndAssetsAgentless(
                new HashSet<>(),
                new HashSet<>(),
                new HashSet<>(Set.of(agentRed)),
                new HashSet<>(Set.of(assetRed))));

    // Act & Assert
    assertThrows(
        ExecutionExecutorException.class,
        () -> executorService.launchExecutorContext(inject, RESOLVED_TARGETS));

    ArgumentCaptor<List<ExecutionTrace>> executionTraces = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository, times(2)).saveAll(executionTraces.capture());
    List<ExecutionTrace> savedTraces =
        executionTraces.getAllValues().stream().flatMap(List::stream).toList();
    assertThat(savedTraces)
        .extracting(ExecutionTrace::getStatus)
        .containsOnly(ExecutionTraceStatus.ASSET_CLEARANCE_RESTRICTED);
    assertThat(savedTraces)
        .extracting(ExecutionTrace::getMessage)
        .containsExactlyInAnyOrder("Asset not targeted", "Asset not targeted");
    assertThat(inject.getStatus().orElseThrow().getExpectedAgentCount()).isOne();
  }

  @Test
  void test_saveInactiveAgentsTraces_withAgents() {
    // Init datas
    Endpoint endpoint = EndpointFixture.createEndpoint();
    Agent agent = AgentFixture.createDefaultAgentSession();
    agent.setAsset(endpoint);
    agent.setLastSeen(Instant.now().minus(5, ChronoUnit.DAYS));
    endpoint.setAgents(List.of(agent));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveInactiveAgentsTraces(new HashSet<>(Set.of(agent)), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    assertEquals(
        ExecutionTraceStatus.AGENT_INACTIVE, executionTrace.getValue().getFirst().getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, executionTrace.getValue().getFirst().getAction());
    assertEquals(
        "Agent "
            + agent.getExecutedByUser()
            + " is inactive for the asset "
            + agent.getAsset().getName(),
        executionTrace.getValue().getFirst().getMessage());
  }

  @Test
  void test_saveInactiveAgentsTraces_withoutAgents() {
    // Init datas
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveInactiveAgentsTraces(new HashSet<>(), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository, never()).saveAll(executionTrace.capture());
  }

  @Test
  void test_saveWithoutExecutorAgentsTraces_withAgents() {
    // Init datas
    Endpoint endpoint = EndpointFixture.createEndpoint();
    Agent agent = AgentFixture.createDefaultAgentSession();
    agent.setAsset(endpoint);
    agent.setExecutor(null);
    endpoint.setAgents(List.of(agent));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveWithoutExecutorAgentsTraces(new HashSet<>(Set.of(agent)), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    assertEquals(ExecutionTraceStatus.ERROR, executionTrace.getValue().getFirst().getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, executionTrace.getValue().getFirst().getAction());
    assertEquals(
        "Cannot find the executor for the agent "
            + agent.getExecutedByUser()
            + " from the asset "
            + agent.getAsset().getName(),
        executionTrace.getValue().getFirst().getMessage());
  }

  @Test
  void test_saveWithoutExecutorAgentsTraces_withoutAgents() {
    // Init datas
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveWithoutExecutorAgentsTraces(new HashSet<>(), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository, never()).saveAll(executionTrace.capture());
  }

  @Test
  void test_saveCrowdstrikeSentineloneAgentsErrorTraces() {
    // Init datas
    Endpoint endpoint = EndpointFixture.createEndpoint();
    Agent agent = AgentFixture.createDefaultAgentSession();
    agent.setAsset(endpoint);
    endpoint.setAgents(List.of(agent));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveAgentsErrorTraces(
        new Exception("EXCEPTION !!"), new HashSet<>(Set.of(agent)), injectStatus);
    // Asserts
    ArgumentCaptor<List<ExecutionTrace>> executionTrace = ArgumentCaptor.forClass(List.class);
    verify(executionTraceRepository).saveAll(executionTrace.capture());
    assertEquals(ExecutionTraceStatus.ERROR, executionTrace.getValue().getFirst().getStatus());
    assertEquals(ExecutionTraceAction.COMPLETE, executionTrace.getValue().getFirst().getAction());
    assertEquals("EXCEPTION !!", executionTrace.getValue().getFirst().getMessage());
  }

  @Test
  void test_saveDistributionTrace_withAgents_savesGlobalInfoTrace() {
    // Init datas
    Endpoint endpoint = EndpointFixture.createEndpoint();
    endpoint.setId("endpoint-1");
    Agent agent = AgentFixture.createDefaultAgentSession();
    agent.setAsset(endpoint);
    endpoint.setAgents(List.of(agent));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveDistributionTrace(new HashSet<>(Set.of(agent)), injectStatus);
    // Asserts
    ArgumentCaptor<ExecutionTrace> executionTrace = ArgumentCaptor.forClass(ExecutionTrace.class);
    verify(executionTraceRepository).save(executionTrace.capture());
    // Global trace: no agent and no context identifiers so it surfaces in the "Execution details"
    // tab timeline.
    assertThat(executionTrace.getValue().getAgent()).isNull();
    assertThat(executionTrace.getValue().getIdentifiers()).isEmpty();
    assertEquals(ExecutionTraceStatus.INFO, executionTrace.getValue().getStatus());
    assertEquals(ExecutionTraceAction.START, executionTrace.getValue().getAction());
    assertEquals("Distributing inject", executionTrace.getValue().getMessage());
  }

  @Test
  void test_saveDistributionTrace_withoutAgents_savesNothing() {
    // Init datas
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    // Run method to test
    executorService.saveDistributionTrace(new HashSet<>(), injectStatus);
    // Asserts
    verify(executionTraceRepository, never()).save(any(ExecutionTrace.class));
  }

  @Nested
  @DisplayName("launchExecutorContext with active agents")
  class LaunchExecutorContextWithAgentsTests {

    private Inject createInjectWithActiveAgent(Executor executor) throws JsonProcessingException {
      Endpoint endpoint = EndpointFixture.createEndpoint();
      endpoint.setId("endpoint-" + UUID.randomUUID());
      Agent agent = AgentFixture.createDefaultAgentSession(executor);
      agent.setAsset(endpoint);
      agent.setLastSeen(Instant.now());
      agent.setStatus(AgentStatus.ACTIVE);
      endpoint.setAgents(List.of(agent));

      Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
      Injector injector = InjectorFixture.createDefaultPayloadInjector();
      Map<String, String> executorCommands = new HashMap<>();
      executorCommands.put(
          Endpoint.PLATFORM_TYPE.Windows.name() + "." + Endpoint.PLATFORM_ARCH.x86_64, "x86_64");
      injector.setExecutorCommands(executorCommands);
      Inject inject =
          InjectFixture.createTechnicalInject(
              InjectorContractFixture.createPayloadInjectorContract(injector, payloadCommand),
              "Inject",
              endpoint);
      inject.setStatus(InjectStatusFixture.createPendingInjectStatus());

      when(injectService.toAgentsAndAgentlessAssets(RESOLVED_TARGETS))
          .thenReturn(
              new AgentsAndAssetsAgentless(
                  new HashSet<>(Set.of(agent)), new HashSet<>(), new HashSet<>(), new HashSet<>()));
      return inject;
    }

    private void stubConnectorInstanceOfExecutor(
        String executorId, ConnectorInstancePersisted instance) {
      ConnectorInstanceConfigurationRepository.ConnectorIdsFromDatabase ids =
          mock(ConnectorInstanceConfigurationRepository.ConnectorIdsFromDatabase.class);
      when(ids.getConnectorInstanceId()).thenReturn(instance.getId());
      when(connectorInstanceConfigurationRepository.findInstanceAndCatalogIdsByKeyValueAndTenantId(
              eq("EXECUTOR_ID"), eq(executorId), anyString()))
          .thenReturn(ids);
      when(connectorInstanceRepository.findById(instance.getId()))
          .thenReturn(Optional.of(instance));
    }

    @Test
    @DisplayName(
        "Given active agent with executor and connector instance, should route via requestForInstance")
    void given_activeAgentWithExecutor_should_routeViaRequestForInstance() throws Exception {
      // Arrange
      Executor executor = new Executor();
      executor.setId("executor-1");
      executor.setName("CrowdStrike");
      executor.setType("openaev_crowdstrike");
      executor.setExternal(true);

      Inject inject = createInjectWithActiveAgent(executor);
      Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
      exercise.setId("simulation-1");
      inject.setExercise(exercise);

      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      ConnectorInstancePersisted connectorInstance = new ConnectorInstancePersisted();
      connectorInstance.setId("instance-1");
      stubConnectorInstanceOfExecutor(executor.getId(), connectorInstance);

      ExecutorContextService mockContextService = mock(ExecutorContextService.class);
      when(manager.requestForInstance(eq(connectorInstance), eq(ExecutorContextService.class)))
          .thenReturn(mockContextService);
      when(mockContextService.launchBatchExecutorSubprocess(
              any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.of("token"));

      // Act
      executorService.launchExecutorContext(inject, RESOLVED_TARGETS);

      // Assert
      verify(connectorInstanceConfigurationRepository)
          .findInstanceAndCatalogIdsByKeyValueAndTenantId(
              eq("EXECUTOR_ID"), eq(executor.getId()), anyString());
      verify(manager).requestForInstance(eq(connectorInstance), eq(ExecutorContextService.class));
      verify(mockContextService)
          .launchBatchExecutorSubprocess(eq(inject), any(), any(), anyString(), any());
      verify(mockContextService)
          .launchExecutorSubprocess(eq(inject), any(Endpoint.class), any(), anyString(), any());
      // The agent count resolved at launch is persisted on the status so the COMPLETE callback
      // path can decide completion without re-resolving the asset/agent graph.
      ArgumentCaptor<InjectStatus> statusCaptor = ArgumentCaptor.forClass(InjectStatus.class);
      verify(injectStatusRepository).save(statusCaptor.capture());
      assertThat(statusCaptor.getValue().getExpectedAgentCount()).isEqualTo(1);

      ArgumentCaptor<AuditEvent> eventCaptor = ArgumentCaptor.forClass(AuditEvent.class);
      verify(auditLogger).logEvent(eventCaptor.capture());
      AuditEvent event = eventCaptor.getValue();
      assertThat(event.getEventType()).isEqualTo(EventType.EXECUTION);
      assertThat(event.getEventScope()).isEqualTo(AuditEventScope.INJECT_QUEUED);
      assertThat(event.getEventStatus()).isEqualTo(EventStatus.SUCCESS);
      assertThat(event.getOrigin()).isEqualTo(AuditEventOrigin.SYSTEM);
      assertThat(event.getResourceType()).isEqualTo(ResourceType.INJECT);
      assertThat(event.getResourceId()).isEqualTo(inject.getId());
      assertThat(event.getMessage())
          .isEqualTo(
              "Inject '%s' executing on '%s' agent(s)"
                  .formatted(inject.getTitle(), executor.getName()));
      assertThat(event.getContextData().get("inject_id")).isEqualTo(inject.getId());
      assertThat(event.getContextData().get("inject_name")).isEqualTo(inject.getTitle());
      assertThat(event.getContextData().get("executor_id")).isEqualTo(executor.getId());
      assertThat(event.getContextData().get("executor_type")).isEqualTo(executor.getType());
      assertThat(event.getContextData().get("agent_ids")).isInstanceOf(List.class);
      assertThat((List<?>) event.getContextData().get("agent_ids")).hasSize(1);
      assertThat(event.getContextData().get("simulation_id")).isEqualTo(exercise.getId());
    }

    @Test
    @DisplayName(
        "Given active agent without simulation, should log executing event without simulation id")
    void given_activeAgentWithoutSimulation_should_logExecutingEventWithoutSimulationId()
        throws Exception {
      // Arrange
      Executor executor = new Executor();
      executor.setId("executor-no-simulation");
      executor.setName("CrowdStrike");
      executor.setType("openaev_crowdstrike");
      executor.setExternal(true);

      Inject inject = createInjectWithActiveAgent(executor);
      inject.setExercise(null);

      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      ConnectorInstancePersisted connectorInstance = new ConnectorInstancePersisted();
      connectorInstance.setId("instance-no-simulation");
      stubConnectorInstanceOfExecutor(executor.getId(), connectorInstance);

      ExecutorContextService mockContextService = mock(ExecutorContextService.class);
      when(manager.requestForInstance(eq(connectorInstance), eq(ExecutorContextService.class)))
          .thenReturn(mockContextService);
      when(mockContextService.launchBatchExecutorSubprocess(
              any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.of("token"));

      // Act
      executorService.launchExecutorContext(inject, RESOLVED_TARGETS);

      // Assert
      ArgumentCaptor<AuditEvent> eventCaptor = ArgumentCaptor.forClass(AuditEvent.class);
      verify(auditLogger).logEvent(eventCaptor.capture());
      AuditEvent event = eventCaptor.getValue();
      assertThat(event.getEventScope()).isEqualTo(AuditEventScope.INJECT_QUEUED);
      assertThat(event.getOrigin()).isEqualTo(AuditEventOrigin.SYSTEM);
      assertThat(event.getContextData().get("executor_id")).isEqualTo(executor.getId());
      assertThat(event.getContextData()).doesNotContainKey("simulation_id");
    }

    @Test
    @DisplayName(
        "Given executor context service throws exception, should save error traces for all agents")
    void given_executorContextServiceThrows_should_saveErrorTraces() throws Exception {
      // Arrange
      Executor executor = new Executor();
      executor.setId("executor-fail");
      executor.setName("FailingExecutor");
      executor.setType("openaev_failing");
      executor.setExternal(true);

      Inject inject = createInjectWithActiveAgent(executor);

      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      ConnectorInstancePersisted connectorInstance = new ConnectorInstancePersisted();
      connectorInstance.setId("instance-fail");
      stubConnectorInstanceOfExecutor(executor.getId(), connectorInstance);

      ExecutorContextService mockContextService = mock(ExecutorContextService.class);
      when(manager.requestForInstance(eq(connectorInstance), eq(ExecutorContextService.class)))
          .thenReturn(mockContextService);
      when(mockContextService.launchBatchExecutorSubprocess(
              any(), any(), any(), anyString(), any()))
          .thenThrow(new RuntimeException("CrowdStrike API timeout"));
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.of("token"));

      // Act & Assert
      assertThatThrownBy(() -> executorService.launchExecutorContext(inject, RESOLVED_TARGETS))
          .isInstanceOf(ExecutionExecutorException.class)
          .hasMessageContaining("No asset executed");

      // Assert
      ArgumentCaptor<List<ExecutionTrace>> captor = ArgumentCaptor.forClass(List.class);
      verify(executionTraceRepository).saveAll(captor.capture());
      List<ExecutionTrace> errorTraces = captor.getValue();
      assertThat(errorTraces).hasSize(1);
      assertThat(errorTraces.getFirst().getStatus()).isEqualTo(ExecutionTraceStatus.ERROR);
      assertThat(errorTraces.getFirst().getMessage()).isEqualTo("CrowdStrike API timeout");
    }

    @Test
    @DisplayName(
        "Given external executor without connector instance, should trace the agents in error and skip the executor")
    void given_externalExecutorWithoutConnectorInstance_should_traceAgentErrorsAndSkipExecutor()
        throws Exception {
      // Arrange: no connector instance owns the executor on the tenant
      Executor executor = new Executor();
      executor.setId("executor-no-instance");
      executor.setName("CrowdStrike");
      executor.setType("openaev_crowdstrike");
      executor.setExternal(true);
      Inject inject = createInjectWithActiveAgent(executor);
      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      // Act & Assert: final for this executor, so no asset is executed
      assertThatThrownBy(() -> executorService.launchExecutorContext(inject, RESOLVED_TARGETS))
          .isInstanceOf(ExecutionExecutorException.class)
          .hasMessageContaining("No asset executed");

      // Assert
      ArgumentCaptor<List<ExecutionTrace>> captor = ArgumentCaptor.forClass(List.class);
      verify(executionTraceRepository).saveAll(captor.capture());
      assertThat(captor.getValue())
          .singleElement()
          .satisfies(
              trace -> {
                assertThat(trace.getStatus()).isEqualTo(ExecutionTraceStatus.ERROR);
                assertThat(trace.getMessage())
                    .isEqualTo("No connector instance found for executor ID: " + executor.getId());
              });
      verify(manager, never()).requestForInstance(any(), any());
      verify(agentServiceAccountPrivilegeService, never())
          .findTokenUserServiceAccountByTenant(anyString());
    }

    @Test
    @DisplayName(
        "Given no service account token on the tenant, should trace the agents in error and skip the executor")
    void given_noServiceAccountToken_should_traceAgentErrorsAndSkipExecutor() throws Exception {
      // Arrange
      Executor executor = new Executor();
      executor.setId("executor-no-token");
      executor.setName("CrowdStrike");
      executor.setType("openaev_crowdstrike");
      executor.setExternal(true);
      Inject inject = createInjectWithActiveAgent(executor);
      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);
      ConnectorInstancePersisted connectorInstance = new ConnectorInstancePersisted();
      connectorInstance.setId("instance-no-token");
      stubConnectorInstanceOfExecutor(executor.getId(), connectorInstance);
      ExecutorContextService mockContextService = mock(ExecutorContextService.class);
      when(manager.requestForInstance(eq(connectorInstance), eq(ExecutorContextService.class)))
          .thenReturn(mockContextService);
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.empty());

      // Act & Assert: final for this executor, so no asset is executed
      assertThatThrownBy(() -> executorService.launchExecutorContext(inject, RESOLVED_TARGETS))
          .isInstanceOf(ExecutionExecutorException.class)
          .hasMessageContaining("No asset executed");

      // Assert
      ArgumentCaptor<List<ExecutionTrace>> captor = ArgumentCaptor.forClass(List.class);
      verify(executionTraceRepository).saveAll(captor.capture());
      assertThat(captor.getValue())
          .singleElement()
          .satisfies(
              trace -> {
                assertThat(trace.getStatus()).isEqualTo(ExecutionTraceStatus.ERROR);
                assertThat(trace.getMessage()).isEqualTo("Token not found");
              });
      verifyNoInteractions(mockContextService);
    }

    @Test
    @DisplayName(
        "Given agents on two different executors, should dispatch to each executor separately")
    void given_agentsOnTwoExecutors_should_dispatchToEachSeparately() throws Exception {
      // Arrange
      Executor executor1 = new Executor();
      executor1.setId("executor-cs-1");
      executor1.setName("CrowdStrike 1");
      executor1.setType("openaev_crowdstrike");
      executor1.setExternal(true);

      Executor executor2 = new Executor();
      executor2.setId("executor-cs-2");
      executor2.setName("CrowdStrike 2");
      executor2.setType("openaev_crowdstrike");
      executor2.setExternal(true);

      Endpoint endpoint1 = EndpointFixture.createEndpoint();
      endpoint1.setId("endpoint-1");
      Agent agent1 = AgentFixture.createDefaultAgentSession(executor1);
      agent1.setAsset(endpoint1);
      agent1.setLastSeen(Instant.now());
      agent1.setStatus(AgentStatus.ACTIVE);

      Endpoint endpoint2 = EndpointFixture.createEndpoint();
      endpoint2.setId("endpoint-2");
      Agent agent2 = AgentFixture.createDefaultAgentSession(executor2);
      agent2.setAsset(endpoint2);
      agent2.setLastSeen(Instant.now());
      agent2.setStatus(AgentStatus.ACTIVE);

      Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
      Injector injector = InjectorFixture.createDefaultPayloadInjector();
      Inject inject =
          InjectFixture.createTechnicalInject(
              InjectorContractFixture.createPayloadInjectorContract(injector, payloadCommand),
              "Inject",
              endpoint1);
      inject.setStatus(InjectStatusFixture.createPendingInjectStatus());

      when(injectService.toAgentsAndAgentlessAssets(RESOLVED_TARGETS))
          .thenReturn(
              new AgentsAndAssetsAgentless(
                  new HashSet<>(Set.of(agent1, agent2)),
                  new HashSet<>(),
                  new HashSet<>(),
                  new HashSet<>()));

      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      ConnectorInstancePersisted instance1 = new ConnectorInstancePersisted();
      instance1.setId("instance-cs-1");
      ConnectorInstancePersisted instance2 = new ConnectorInstancePersisted();
      instance2.setId("instance-cs-2");

      stubConnectorInstanceOfExecutor("executor-cs-1", instance1);
      stubConnectorInstanceOfExecutor("executor-cs-2", instance2);

      ExecutorContextService mockCtx1 = mock(ExecutorContextService.class);
      ExecutorContextService mockCtx2 = mock(ExecutorContextService.class);

      when(manager.requestForInstance(eq(instance1), eq(ExecutorContextService.class)))
          .thenReturn(mockCtx1);
      when(manager.requestForInstance(eq(instance2), eq(ExecutorContextService.class)))
          .thenReturn(mockCtx2);
      when(mockCtx1.launchBatchExecutorSubprocess(any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(mockCtx2.launchBatchExecutorSubprocess(any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.of("token"));
      when(injectService.getAuthorisationCodeIfNeeded(inject)).thenReturn("authorisation-code");

      // Act
      executorService.launchExecutorContext(inject, RESOLVED_TARGETS);

      // Assert
      verify(manager).requestForInstance(eq(instance1), eq(ExecutorContextService.class));
      verify(manager).requestForInstance(eq(instance2), eq(ExecutorContextService.class));
      // One authorisation code for the inject, the same for every executor and agent
      verify(injectService, times(1)).getAuthorisationCodeIfNeeded(inject);
      verify(mockCtx1)
          .launchBatchExecutorSubprocess(
              eq(inject), any(), any(), anyString(), eq("authorisation-code"));
      verify(mockCtx2)
          .launchBatchExecutorSubprocess(
              eq(inject), any(), any(), anyString(), eq("authorisation-code"));
      verify(mockCtx1)
          .launchExecutorSubprocess(
              eq(inject), any(Endpoint.class), eq(agent1), anyString(), eq("authorisation-code"));
      verify(mockCtx2)
          .launchExecutorSubprocess(
              eq(inject), any(Endpoint.class), eq(agent2), anyString(), eq("authorisation-code"));

      ArgumentCaptor<AuditEvent> eventCaptor = ArgumentCaptor.forClass(AuditEvent.class);
      verify(auditLogger, times(2)).logEvent(eventCaptor.capture());
      List<AuditEvent> events = eventCaptor.getAllValues();
      assertThat(events)
          .allSatisfy(
              event -> assertThat(event.getEventScope()).isEqualTo(AuditEventScope.INJECT_QUEUED));
      assertThat(events).extracting(AuditEvent::getResourceId).containsOnly(inject.getId());
      List<String> queuedAgentIds =
          events.stream()
              .map(event -> event.getContextData().get("agent_ids"))
              .filter(List.class::isInstance)
              .map(value -> (List<?>) value)
              .flatMap(List::stream)
              .map(String::valueOf)
              .toList();
      assertThat(queuedAgentIds).containsExactlyInAnyOrder(agent1.getId(), agent2.getId());
    }

    @Test
    @DisplayName(
        "Given a Caldera executor among the inject's executors, should always create one code")
    void given_calderaExecutor_should_alwaysCreateOneAuthorisationCode() throws Exception {
      // Arrange
      Executor executor1 = new Executor();
      executor1.setId("executor-cs-1");
      executor1.setName("CrowdStrike 1");
      executor1.setType("openaev_crowdstrike");
      executor1.setExternal(true);

      Executor executor2 = new Executor();
      executor2.setId("executor-cs-2");
      executor2.setName("Caldera");
      executor2.setType(CALDERA_EXECUTOR_TYPE);
      executor2.setExternal(true);

      Endpoint endpoint1 = EndpointFixture.createEndpoint();
      endpoint1.setId("endpoint-1");
      Agent agent1 = AgentFixture.createDefaultAgentSession(executor1);
      agent1.setAsset(endpoint1);
      agent1.setLastSeen(Instant.now());
      agent1.setStatus(AgentStatus.ACTIVE);

      Endpoint endpoint2 = EndpointFixture.createEndpoint();
      endpoint2.setId("endpoint-2");
      Agent agent2 = AgentFixture.createDefaultAgentSession(executor2);
      agent2.setAsset(endpoint2);
      agent2.setLastSeen(Instant.now());
      agent2.setStatus(AgentStatus.ACTIVE);

      Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
      Injector injector = InjectorFixture.createDefaultPayloadInjector();
      Inject inject =
          InjectFixture.createTechnicalInject(
              InjectorContractFixture.createPayloadInjectorContract(injector, payloadCommand),
              "Inject",
              endpoint1);
      inject.setStatus(InjectStatusFixture.createPendingInjectStatus());

      when(injectService.toAgentsAndAgentlessAssets(RESOLVED_TARGETS))
          .thenReturn(
              new AgentsAndAssetsAgentless(
                  new HashSet<>(Set.of(agent1, agent2)),
                  new HashSet<>(),
                  new HashSet<>(),
                  new HashSet<>()));

      Manager manager = mock(Manager.class);
      when(managerFactory.getManager(anyString())).thenReturn(manager);

      ConnectorInstancePersisted instance1 = new ConnectorInstancePersisted();
      instance1.setId("instance-cs-1");
      ConnectorInstancePersisted instance2 = new ConnectorInstancePersisted();
      instance2.setId("instance-cs-2");

      stubConnectorInstanceOfExecutor("executor-cs-1", instance1);
      stubConnectorInstanceOfExecutor("executor-cs-2", instance2);

      ExecutorContextService mockCtx1 = mock(ExecutorContextService.class);
      ExecutorContextService mockCtx2 = mock(ExecutorContextService.class);

      when(manager.requestForInstance(eq(instance1), eq(ExecutorContextService.class)))
          .thenReturn(mockCtx1);
      when(manager.requestForInstance(eq(instance2), eq(ExecutorContextService.class)))
          .thenReturn(mockCtx2);
      when(mockCtx1.launchBatchExecutorSubprocess(any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(mockCtx2.launchBatchExecutorSubprocess(any(), any(), any(), anyString(), any()))
          .thenReturn(List.of());
      when(agentServiceAccountPrivilegeService.findTokenUserServiceAccountByTenant(anyString()))
          .thenReturn(Optional.of("token"));
      when(injectService.createAuthorisationCode(inject)).thenReturn("authorisation-code");

      // Act
      executorService.launchExecutorContext(inject, RESOLVED_TARGETS);

      // Assert: Caldera needs the code to run the command, even without secrets nor documents
      verify(injectService, times(1)).createAuthorisationCode(inject);
      verify(injectService, never()).getAuthorisationCodeIfNeeded(any(Inject.class));
      verify(mockCtx1)
          .launchBatchExecutorSubprocess(
              eq(inject), any(), any(), anyString(), eq("authorisation-code"));
      verify(mockCtx2)
          .launchBatchExecutorSubprocess(
              eq(inject), any(), any(), anyString(), eq("authorisation-code"));
    }
  }
}

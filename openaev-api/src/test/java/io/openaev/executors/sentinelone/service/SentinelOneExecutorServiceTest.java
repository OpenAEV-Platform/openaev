package io.openaev.executors.sentinelone.service;

import static io.openaev.integration.impl.executors.sentinelone.SentinelOneExecutorIntegration.SENTINELONE_EXECUTOR_NAME;
import static io.openaev.integration.impl.executors.sentinelone.SentinelOneExecutorIntegration.SENTINELONE_EXECUTOR_TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.model.AgentRegisterInput;
import io.openaev.executors.sentinelone.client.SentinelOneExecutorClient;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.model.SentinelOneAction;
import io.openaev.executors.sentinelone.model.SentinelOneAgent;
import io.openaev.service.AgentService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.EndpointService;
import io.openaev.utils.fixtures.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class SentinelOneExecutorServiceTest {

  @Mock private SentinelOneExecutorClient client;
  @Mock private SentinelOneExecutorConfig config;
  @Mock private LicenseCacheManager licenseCacheManager;
  @Mock private AssetGroupService assetGroupService;
  @Mock private EnterpriseEditionService enterpriseEditionService;
  @Mock private EndpointService endpointService;
  @Mock private AgentService agentService;
  @Mock private ExecutorService executorService;
  @Mock private OpenAEVConfig openAEVConfig;

  @Mock private TenantScopedTransaction tenantTx;

  @InjectMocks private SentinelOneExecutorService sentinelOneExecutorService;

  @InjectMocks private SentinelOneExecutorContextService sentinelOneExecutorContextService;

  private SentinelOneAgent sentinelOneAgent;
  private Executor sentinelOneExecutor;

  @BeforeEach
  void setUp() {
    lenient().when(executorService.getSendDeadline()).thenReturn(Instant.MAX);
    sentinelOneAgent = SentinelOneDeviceFixture.createDefaultSentinelOneAgent();
    sentinelOneExecutor = new Executor();
    sentinelOneExecutor.setName(SENTINELONE_EXECUTOR_NAME);
    sentinelOneExecutor.setType(SENTINELONE_EXECUTOR_TYPE);
    sentinelOneExecutor.setTenantId(Tenant.DEFAULT_TENANT_UUID);
    // The service wraps run() in tenantTx.execute(...): make the mock actually invoke the
    // supplied work, otherwise doRun() never happens and the tests below have nothing to verify.
    lenient()
        .when(tenantTx.execute(any(), any(java.util.function.Supplier.class)))
        .thenAnswer(
            invocation -> {
              java.util.function.Supplier<?> work = invocation.getArgument(1);
              return work.get();
            });
  }

  @Test
  void test_run_sentinelone() {
    // Init datas
    when(client.agents()).thenReturn(Set.of(sentinelOneAgent));
    sentinelOneExecutorService.setExecutor(sentinelOneExecutor);
    // Run method to test
    sentinelOneExecutorService.run();
    // Asserts
    ArgumentCaptor<String> executorIdCaptor = ArgumentCaptor.forClass(String.class);
    verify(agentService)
        .getAgentsByExecutorIdAndTenantId(
            executorIdCaptor.capture(), eq(Tenant.DEFAULT_TENANT_UUID));
    assertEquals(sentinelOneExecutor.getId(), executorIdCaptor.getValue());

    ArgumentCaptor<List<AgentRegisterInput>> inputsCaptor = ArgumentCaptor.forClass(List.class);
    ArgumentCaptor<List<Agent>> agents = ArgumentCaptor.forClass(List.class);
    verify(endpointService).syncAgentsEndpoints(inputsCaptor.capture(), agents.capture(), any());
    assertEquals(1, inputsCaptor.getValue().size());
    assertEquals(0, agents.getValue().size());

    ArgumentCaptor<AssetGroup> assetGroupCaptor = ArgumentCaptor.forClass(AssetGroup.class);
    ArgumentCaptor<String> tenantCaptor = ArgumentCaptor.forClass(String.class);
    verify(assetGroupService, times(3))
        .createOrUpdateAssetGroupWithoutDynamicAssets(
            assetGroupCaptor.capture(), tenantCaptor.capture());
    assertEquals(
        sentinelOneExecutor.getTenantId(),
        tenantCaptor.getValue(),
        "the asset group must be attributed to the executor's own tenant");
    assertEquals(3, assetGroupCaptor.getAllValues().size());
    assertEquals(
        sentinelOneAgent.getAccountId(),
        assetGroupCaptor.getAllValues().get(0).getExternalReference());
    assertEquals(
        sentinelOneAgent.getGroupId(),
        assetGroupCaptor.getAllValues().get(1).getExternalReference());
    assertEquals(
        sentinelOneAgent.getSiteId(),
        assetGroupCaptor.getAllValues().get(2).getExternalReference());
  }

  @Test
  void given_agentsInDistinctGroups_should_addEachEndpointToTheGroupsOfItsAgent() {
    // Arrange: two SentinelOne agents in distinct accounts, sites and groups
    SentinelOneAgent otherSentinelOneAgent =
        SentinelOneDeviceFixture.createDefaultSentinelOneAgent();
    otherSentinelOneAgent.setUuid("otherExternalRefSentinelOne");
    otherSentinelOneAgent.setAccountId("otherAccountId");
    otherSentinelOneAgent.setSiteId("otherSiteId");
    otherSentinelOneAgent.setGroupId("otherGroupId");
    when(client.agents()).thenReturn(Set.of(sentinelOneAgent, otherSentinelOneAgent));
    Endpoint endpoint = EndpointFixture.createEndpoint();
    Endpoint otherEndpoint = EndpointFixture.createEndpoint();
    when(endpointService.syncAgentsEndpoints(any(), any(), any()))
        .thenReturn(
            List.of(
                AgentFixture.createAgent(endpoint, sentinelOneAgent.getUuid()),
                AgentFixture.createAgent(otherEndpoint, otherSentinelOneAgent.getUuid())));
    sentinelOneExecutorService.setExecutor(sentinelOneExecutor);

    // Act
    sentinelOneExecutorService.run();

    // Assert: each account, site and group holds the endpoint of its own agent only
    ArgumentCaptor<AssetGroup> assetGroupCaptor = ArgumentCaptor.forClass(AssetGroup.class);
    verify(assetGroupService, times(6))
        .createOrUpdateAssetGroupWithoutDynamicAssets(assetGroupCaptor.capture(), any());
    Map<String, List<Asset>> assetsByGroup = new HashMap<>();
    assetGroupCaptor
        .getAllValues()
        .forEach(group -> assetsByGroup.put(group.getExternalReference(), group.getAssets()));
    assertThat(assetsByGroup)
        .containsOnlyKeys(
            "accountId", "siteId", "groupId", "otherAccountId", "otherSiteId", "otherGroupId");
    for (String groupId : List.of("accountId", "siteId", "groupId")) {
      assertThat(assetsByGroup.get(groupId)).as(groupId).containsExactly(endpoint);
    }
    for (String groupId : List.of("otherAccountId", "otherSiteId", "otherGroupId")) {
      assertThat(assetsByGroup.get(groupId)).as(groupId).containsExactly(otherEndpoint);
    }
  }

  @Test
  void test_launchBatchExecutorSubprocess_sentinelone()
      throws JsonProcessingException, InterruptedException {
    // Init datas
    when(licenseCacheManager.getEnterpriseEditionInfo()).thenReturn(null);
    doNothing().when(enterpriseEditionService).throwEEExecutorService(any(), any(), any());
    when(config.getApiBatchExecutionActionPagination()).thenReturn(1);
    when(config.getWindowsScriptId()).thenReturn("1234567890");
    Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
    Injector injector = InjectorFixture.createDefaultPayloadInjector();
    Map<String, String> executorCommands = new HashMap<>();
    executorCommands.put(
        Endpoint.PLATFORM_TYPE.Windows.name() + "." + Endpoint.PLATFORM_ARCH.x86_64, "x86_64");
    injector.setExecutorCommands(executorCommands);
    Inject inject =
        InjectFixture.createTechnicalInject(
            InjectorContractFixture.createPayloadInjectorContractWithDefaultDomain(
                injector, payloadCommand),
            "Inject",
            EndpointFixture.createEndpoint());
    inject.setId("injectId");
    List<Agent> agents =
        List.of(AgentFixture.createAgent(EndpointFixture.createEndpoint(), "12345"));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    when(executorService.manageWithoutPlatformAgents(agents, injectStatus)).thenReturn(agents);
    when(openAEVConfig.getBaseUrlForAgent()).thenReturn("http://localhost:8080");
    // Run method to test
    sentinelOneExecutorContextService.launchBatchExecutorSubprocess(
        inject, new HashSet<>(agents), injectStatus, "token");
    // Executor scheduled so we have to wait before the execution
    Thread.sleep(1000);
    // Asserts
    ArgumentCaptor<String> agentId = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> scriptName = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> commandEncoded = ArgumentCaptor.forClass(String.class);
    verify(client).executeScript(agentId.capture(), scriptName.capture(), commandEncoded.capture());
    assertEquals("12345", agentId.getValue());
    assertEquals("1234567890", scriptName.getValue());
    // The inject command must be shipped as-is: no implant cleanup is inlined, otherwise the
    // SentinelOne remote script queue saturates and injects time out (regression guard).
    String decodedWindows =
        new String(
            Base64.getDecoder().decode(commandEncoded.getValue()), StandardCharsets.UTF_16LE);
    assertEquals("x86_64", decodedWindows);
    assertEquals("eAA4ADYAXwA2ADQA", commandEncoded.getValue());
  }

  @Test
  void test_launchBatchExecutorSubprocess_sentinelone_unix()
      throws JsonProcessingException, InterruptedException {
    // Init datas
    when(licenseCacheManager.getEnterpriseEditionInfo()).thenReturn(null);
    doNothing().when(enterpriseEditionService).throwEEExecutorService(any(), any(), any());
    when(config.getApiBatchExecutionActionPagination()).thenReturn(1);
    when(config.getUnixScriptId()).thenReturn("unixScript");
    Command payloadCommand = PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami");
    Injector injector = InjectorFixture.createDefaultPayloadInjector();
    Map<String, String> executorCommands = new HashMap<>();
    executorCommands.put(
        Endpoint.PLATFORM_TYPE.Linux.name() + "." + Endpoint.PLATFORM_ARCH.x86_64, "linuxcmd");
    injector.setExecutorCommands(executorCommands);
    Inject inject =
        InjectFixture.createTechnicalInject(
            InjectorContractFixture.createPayloadInjectorContractWithDefaultDomain(
                injector, payloadCommand),
            "Inject",
            EndpointFixture.createEndpointWithPlatform("linux-ep", Endpoint.PLATFORM_TYPE.Linux));
    inject.setId("injectId");
    List<Agent> agents =
        List.of(
            AgentFixture.createAgent(
                EndpointFixture.createEndpointWithPlatform(
                    "linux-ep", Endpoint.PLATFORM_TYPE.Linux),
                "12345"));
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    when(executorService.manageWithoutPlatformAgents(agents, injectStatus)).thenReturn(agents);
    when(openAEVConfig.getBaseUrlForAgent()).thenReturn("http://localhost:8080");
    // Run method to test
    sentinelOneExecutorContextService.launchBatchExecutorSubprocess(
        inject, new HashSet<>(agents), injectStatus, "token");
    // Executor scheduled so we have to wait before the execution
    Thread.sleep(1000);
    // Asserts
    ArgumentCaptor<String> agentId = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> scriptName = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> commandEncoded = ArgumentCaptor.forClass(String.class);
    verify(client).executeScript(agentId.capture(), scriptName.capture(), commandEncoded.capture());
    assertEquals("12345", agentId.getValue());
    assertEquals("unixScript", scriptName.getValue());
    // Unix command is UTF-8 encoded and shipped without any inlined cleanup (regression guard).
    String decodedUnix =
        new String(Base64.getDecoder().decode(commandEncoded.getValue()), StandardCharsets.UTF_8);
    assertEquals("linuxcmd", decodedUnix);
  }

  @Test
  void given_failureOnOneAgent_should_stillDispatchTheFollowingAgents() {
    // Arrange: one batch of 3 actions, the second agent fails
    sentinelOneExecutorContextService.setScheduler(immediateScheduler());
    when(config.getApiBatchExecutionActionPagination()).thenReturn(3);
    List<SentinelOneAction> actions = new ArrayList<>();
    for (int i = 1; i <= 3; i++) {
      SentinelOneAction action = new SentinelOneAction();
      action.setAgentExternalReference("agent-" + i);
      action.setScriptId("script");
      action.setCommandEncoded("encoded-" + i);
      actions.add(action);
    }
    lenient()
        .doThrow(new RuntimeException("vendor unavailable"))
        .when(client)
        .executeScript(eq("agent-2"), any(), any());

    // Act
    assertDoesNotThrow(() -> sentinelOneExecutorContextService.executeActions(actions));

    // Assert: agent 3 is still dispatched after the failure on agent 2
    for (int i = 1; i <= 3; i++) {
      verify(client).executeScript("agent-" + i, "script", "encoded-" + i);
    }
  }

  private static ScheduledExecutorService immediateScheduler() {
    ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    doAnswer(
            invocation -> {
              Runnable runnable = invocation.getArgument(0);
              runnable.run();
              return mock(ScheduledFuture.class);
            })
        .when(scheduler)
        .schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    return scheduler;
  }
}

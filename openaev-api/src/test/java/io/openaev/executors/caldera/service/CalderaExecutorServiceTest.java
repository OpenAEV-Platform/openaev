package io.openaev.executors.caldera.service;

import static io.openaev.executors.caldera.service.CalderaExecutorService.toArch;
import static io.openaev.executors.caldera.service.CalderaExecutorService.toPlatform;
import static io.openaev.utils.time.TimeUtils.toInstant;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.*;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.caldera.client.CalderaExecutorClient;
import io.openaev.executors.caldera.client.model.Ability;
import io.openaev.executors.caldera.config.CalderaExecutorConfig;
import io.openaev.executors.caldera.model.Agent;
import io.openaev.rest.exception.AgentException;
import io.openaev.service.AgentService;
import io.openaev.service.EndpointService;
import io.openaev.service.InjectorService;
import io.openaev.service.PlatformSettingsService;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.mapper.EndpointMapper;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class CalderaExecutorServiceTest {

  private static final String CALDERA_AGENT_HOSTNAME = "calderahostname";
  private static final String CALDERA_AGENT_EXTERNAL_REF = "calderaExt";
  private static final String CALDERA_AGENT_IP = "10.10.10.10";
  private static final String CALDERA_AGENT_USERNAME = "openaev_user";

  private static final String CALDERA_EXECUTOR_TYPE = "openaev_caldera_executor";
  private static final String CALDERA_EXECUTOR_NAME = "Caldera";

  private String DATE;

  @Mock private ExecutorService executorService;

  @Mock private CalderaExecutorClient client;

  @Mock private CalderaExecutorConfig config;

  @Mock private InjectorService injectorService;

  @Mock private EndpointService endpointService;

  @Mock private AgentService agentService;

  @Mock private PlatformSettingsService platformSettingsService;

  @Mock private Executor executor;

  @Mock private TenantScopedTransaction tenantTx;

  @Mock private java.util.concurrent.Executor bannerExecutor;

  @InjectMocks private CalderaExecutorService calderaExecutorService;

  @InjectMocks private CalderaExecutorContextService calderaExecutorContextService;

  private Endpoint calderaEndpoint;
  private Endpoint randomEndpoint;
  private io.openaev.database.model.Agent agentEndpoint;
  private Agent calderaAgent;
  private Agent randomAgent;
  private Executor calderaExecutor;
  private Executor randomExecutor;

  @BeforeEach
  void setUp() {
    Instant now = Instant.now();
    DateTimeFormatter formatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneId.systemDefault());
    DATE = formatter.format(now);

    calderaAgent = new Agent();
    calderaAgent.setArchitecture("Arch");
    calderaAgent.setPaw(CALDERA_AGENT_EXTERNAL_REF);
    calderaExecutor = new Executor();
    calderaExecutor.setName(CALDERA_EXECUTOR_NAME);
    calderaExecutor.setType(CALDERA_EXECUTOR_TYPE);
    calderaExecutor.setTenantId(Tenant.DEFAULT_TENANT_UUID);
    randomExecutor = new Executor();
    randomExecutor.setName("NAME");
    randomExecutor.setType("TYPE");
    randomExecutor.setTenantId(Tenant.DEFAULT_TENANT_UUID);
    calderaExecutorService.setExecutor(calderaExecutor);
    // The service wraps run() in tenantTx.execute(...): make the mock actually invoke the
    // supplied work, otherwise doRun() never happens and the tests below have nothing to verify.
    lenient()
        .when(tenantTx.execute(any(), any(java.util.function.Supplier.class)))
        .thenAnswer(
            invocation -> {
              java.util.function.Supplier<?> work = invocation.getArgument(1);
              return work.get();
            });

    calderaAgent =
        createAgent(
            CALDERA_AGENT_HOSTNAME,
            CALDERA_AGENT_IP,
            CALDERA_AGENT_EXTERNAL_REF,
            CALDERA_AGENT_USERNAME);
    randomAgent = createAgent("hostname", "1.1.1.1", "ref", CALDERA_AGENT_USERNAME);
    calderaEndpoint = createEndpoint(calderaAgent);
    randomEndpoint = createEndpoint(randomAgent);

    agentEndpoint = new io.openaev.database.model.Agent();
    agentEndpoint.setProcessName(calderaAgent.getExe_name());
    agentEndpoint.setExecutor(calderaExecutor);
    agentEndpoint.setExternalReference(calderaAgent.getPaw());
    agentEndpoint.setPrivilege(io.openaev.database.model.Agent.PRIVILEGE.admin);
    agentEndpoint.setDeploymentMode(io.openaev.database.model.Agent.DEPLOYMENT_MODE.session);
    agentEndpoint.setExecutedByUser(calderaAgent.getUsername());
    agentEndpoint.setLastSeen(toInstant(DATE));
    agentEndpoint.setAsset(calderaEndpoint);
  }

  private Endpoint createEndpoint(Agent agent) {
    Endpoint endpoint = new Endpoint();
    endpoint.setName(agent.getHost());
    endpoint.setDescription("Asset collected by Caldera executor context.");
    endpoint.setIps(EndpointMapper.setIps(agent.getHost_ip_addrs()));
    endpoint.setHostname(agent.getHost());
    endpoint.setPlatform(toPlatform("windows"));
    endpoint.setArch(toArch("amd64"));
    return endpoint;
  }

  private Agent createAgent(String hostname, String ip, String externalRef, String username) {
    Agent agent = new Agent();
    agent.setArchitecture("amd64");
    agent.setPaw(externalRef);
    agent.setPlatform("windows");
    agent.setExe_name("exe");
    agent.setLast_seen(DATE);
    agent.setHost_ip_addrs(new String[] {ip});
    agent.setHost(hostname);
    agent.setUsername(username);
    return agent;
  }

  @Test
  void test_run_WITH_one_endpoint_one_agent() {
    when(client.agents()).thenReturn(List.of(calderaAgent));
    calderaExecutorService.run();
    ArgumentCaptor<io.openaev.database.model.Agent> agentCaptor =
        ArgumentCaptor.forClass(io.openaev.database.model.Agent.class);
    verify(agentService).createOrUpdateAgent(agentCaptor.capture());

    io.openaev.database.model.Agent agent = agentCaptor.getValue();
    assertEquals(CALDERA_AGENT_EXTERNAL_REF, agent.getExternalReference());
  }

  @Test
  void test_run_WITH_2_existing_agents_same_machine() {
    when(client.agents()).thenReturn(List.of(calderaAgent));

    randomEndpoint.setHostname(CALDERA_AGENT_HOSTNAME);
    randomEndpoint.setIps(EndpointMapper.setIps(new String[] {CALDERA_AGENT_IP}));
    calderaExecutorService.run();
    ArgumentCaptor<Endpoint> endpointCaptor = ArgumentCaptor.forClass(Endpoint.class);
    ArgumentCaptor<String> tenantCaptor = ArgumentCaptor.forClass(String.class);
    verify(endpointService).createEndpoint(endpointCaptor.capture(), tenantCaptor.capture());
    assertEquals(
        calderaExecutor.getTenantId(),
        tenantCaptor.getValue(),
        "the endpoint must be attributed to the executor's own tenant");

    Endpoint capturedEndpoint = endpointCaptor.getValue();
    assertEquals(CALDERA_AGENT_HOSTNAME, capturedEndpoint.getHostname());
    assertArrayEquals(new String[] {CALDERA_AGENT_IP}, capturedEndpoint.getIps());
    assertEquals(Endpoint.PLATFORM_TYPE.Windows, capturedEndpoint.getPlatform());
    assertEquals(Endpoint.PLATFORM_ARCH.x86_64, capturedEndpoint.getArch());
  }

  @Nested
  @DisplayName("Caldera unavailable banner")
  class UnavailableBanner {

    /** The write the run asked the banner executor for; nothing has executed it yet. */
    private Runnable requestedBannerWrite() {
      ArgumentCaptor<Runnable> write = ArgumentCaptor.forClass(Runnable.class);
      verify(bannerExecutor).execute(write.capture());
      return write.getValue();
    }

    private void runPlatformWritesInline() {
      lenient()
          .doAnswer(
              invocation -> {
                ((Runnable) invocation.getArgument(1)).run();
                return null;
              })
          .when(tenantTx)
          .executeAsPlatformWrite(any(), any(Runnable.class));
    }

    @Test
    @DisplayName("given Caldera answers, should clear the banner on the executor, not in the run")
    void given_calderaAnswers_should_clearTheBannerOnTheExecutorNotInTheRun() {
      // Arrange
      when(client.agents()).thenReturn(List.of());
      runPlatformWritesInline();

      // Act
      calderaExecutorService.run();

      // Assert: the run only asked; nothing was written, nor nested, on its connection
      Runnable write = requestedBannerWrite();
      verify(tenantTx, never()).executeNewAsPlatformWrite(any(), any(Runnable.class));
      verify(tenantTx, never()).executeAsPlatformWrite(any(), any(Runnable.class));
      verify(platformSettingsService, never()).reportMessageSource(any(), any(), anyBoolean());
      write.run();
      verify(platformSettingsService)
          .reportMessageSource(
              BannerMessage.BANNER_KEYS.CALDERA_UNAVAILABLE,
              CalderaExecutorService.bannerSource(calderaExecutor),
              false);
    }

    @Test
    @DisplayName("given Caldera does not answer, should show the banner on the executor")
    void given_calderaDoesNotAnswer_should_showTheBannerOnTheExecutor() {
      // Arrange
      when(client.agents()).thenThrow(new IllegalStateException("caldera is down"));
      runPlatformWritesInline();

      // Act
      calderaExecutorService.run();
      requestedBannerWrite().run();

      // Assert
      verify(platformSettingsService)
          .reportMessageSource(
              BannerMessage.BANNER_KEYS.CALDERA_UNAVAILABLE,
              CalderaExecutorService.bannerSource(calderaExecutor),
              true);
    }

    @Test
    @DisplayName("given the banner write fails, should not fail the run nor show the banner")
    void given_theBannerWriteFails_should_notFailTheRunNorShowTheBanner() {
      // Arrange: Caldera is healthy, the write is refused
      when(client.agents()).thenReturn(List.of());
      doThrow(new IllegalStateException("no transaction"))
          .when(tenantTx)
          .executeAsPlatformWrite(any(), any(Runnable.class));

      // Act
      assertDoesNotThrow(calderaExecutorService::run);
      Runnable write = requestedBannerWrite();

      // Assert: the failure stays in the write, and is not read as "Caldera is down"
      assertDoesNotThrow(write::run);
      verify(platformSettingsService, never()).reportMessageSource(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("given the executor refuses the write, should not fail the run")
    void given_theExecutorRefusesTheWrite_should_notFailTheRun() {
      // Arrange
      when(client.agents()).thenReturn(List.of());
      doThrow(new java.util.concurrent.RejectedExecutionException("full"))
          .when(bannerExecutor)
          .execute(any());

      // Act + Assert
      assertDoesNotThrow(calderaExecutorService::run);
      verify(platformSettingsService, never()).reportMessageSource(any(), any(), anyBoolean());
    }
  }

  @Nested
  @DisplayName("launchExecutorSubprocess legacy inject fallback")
  class LaunchExecutorSubprocessLegacyFallback {

    @Test
    @DisplayName(
        "given legacy inject without injector, should fallback to contract and call exploit")
    void given_legacyInjectWithoutInjector_should_fallbackToContractAndCallExploit()
        throws AgentException, com.fasterxml.jackson.core.JsonProcessingException {
      // Arrange
      when(config.isEnable()).thenReturn(true);
      Injector injector = InjectorFixture.createDefaultPayloadInjector();
      injector.setId("injectorId");
      InjectorContract contract =
          InjectorContractFixture.createPayloadInjectorContract(
              injector, PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami"));
      Inject inject =
          InjectFixture.createTechnicalInject(
              contract, "Legacy Inject", EndpointFixture.createEndpoint());
      inject.setId("legacyInjectId");
      // inject.setInjector is NOT called — simulates a legacy inject

      Endpoint endpoint = EndpointFixture.createEndpoint();
      io.openaev.database.model.Agent agent = new io.openaev.database.model.Agent();
      agent.setId("agentId");
      agent.setExternalReference("agentExtRef");
      agent.setAsset(endpoint);
      agent.setPrivilege(io.openaev.database.model.Agent.PRIVILEGE.admin);
      agent.setDeploymentMode(io.openaev.database.model.Agent.DEPLOYMENT_MODE.session);
      agent.setExecutedByUser("root");

      Ability ability = new Ability();
      ability.setAbility_id("abilityId");
      calderaExecutorContextService.injectorExecutorAbilities.put(injector.getId(), ability);

      // Act
      calderaExecutorContextService.launchExecutorSubprocess(
          inject, endpoint, agent, "token", "injectAuthorisation");

      // Assert
      verify(client).exploit(eq("base64"), eq("agentExtRef"), eq("abilityId"), any());
    }
  }

  @Nested
  @DisplayName("launchExecutorSubprocess inject authorisation trait")
  class LaunchExecutorSubprocessAuthorisationTrait {

    private Inject inject;
    private io.openaev.database.model.Agent agent;
    private Endpoint endpoint;

    @BeforeEach
    void givenCalderaReadyToExploit() throws JsonProcessingException {
      when(config.isEnable()).thenReturn(true);
      Injector injector = InjectorFixture.createDefaultPayloadInjector();
      injector.setId("injectorId");
      inject =
          InjectFixture.createTechnicalInject(
              InjectorContractFixture.createPayloadInjectorContract(
                  injector, PayloadFixture.createCommand("cmd", "whoami", List.of(), "whoami")),
              "Inject",
              EndpointFixture.createEndpoint());
      inject.setId("injectId");
      inject.setInjector(injector);
      endpoint = EndpointFixture.createEndpoint();
      agent = new io.openaev.database.model.Agent();
      agent.setId("agentId");
      agent.setExternalReference("agentExtRef");
      agent.setAsset(endpoint);
      Ability ability = new Ability();
      ability.setAbility_id("abilityId");
      calderaExecutorContextService.injectorExecutorAbilities.put(injector.getId(), ability);
    }

    private String sentAuthorisationTrait() {
      @SuppressWarnings("unchecked")
      ArgumentCaptor<List<Map<String, String>>> traits = ArgumentCaptor.forClass(List.class);
      verify(client).exploit(eq("base64"), eq("agentExtRef"), eq("abilityId"), traits.capture());
      return traits.getValue().stream()
          .filter(trait -> "injectAuthorisation".equals(trait.get("trait")))
          .findFirst()
          .orElseThrow()
          .get("value");
    }

    @Test
    @DisplayName("Given an authorisation code, should send it as the trait")
    void given_authorisationCode_should_sendItAsTrait() throws AgentException {
      // Act
      calderaExecutorContextService.launchExecutorSubprocess(
          inject, endpoint, agent, "token", "authorisation-code");

      // Assert
      assertEquals("authorisation-code", sentAuthorisationTrait());
    }

    @Test
    @DisplayName(
        "Given no authorisation code, should still send a trait so Caldera runs the command")
    void given_noAuthorisationCode_should_sendPlaceholderTrait() throws AgentException {
      // Act
      calderaExecutorContextService.launchExecutorSubprocess(
          inject, endpoint, agent, "token", null);

      // Assert
      assertEquals(CalderaExecutorContextService.NO_AUTHORISATION, sentAuthorisationTrait());
    }
  }
}

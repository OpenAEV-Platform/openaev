package io.openaev.integration.impl.executors.tanium;

import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.ConnectorInstance;
import io.openaev.database.model.ConnectorType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Executor;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.tanium.client.TaniumExecutorClient;
import io.openaev.executors.tanium.config.TaniumExecutorConfig;
import io.openaev.executors.tanium.service.TaniumExecutorContextService;
import io.openaev.executors.tanium.service.TaniumExecutorService;
import io.openaev.executors.tanium.service.TaniumGarbageCollectorService;
import io.openaev.integration.ComponentRequestEngine;
import io.openaev.integration.Integration;
import io.openaev.integration.annotation.QualifiedComponent;
import io.openaev.integration.configuration.BaseIntegrationConfigurationBuilder;
import io.openaev.service.AgentService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.EndpointService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Slf4j
public class TaniumExecutorIntegration extends Integration {
  public static final String TANIUM_EXECUTOR_DEFAULT_ID = "722ddfb1-6c3b-4b97-91e3-9f606d05892e";
  public static final String TANIUM_EXECUTOR_TYPE = "openaev_tanium";
  public static final String TANIUM_EXECUTOR_NAME = "Tanium";
  private static final String TANIUM_EXECUTOR_DOCUMENTATION_LINK =
      "https://docs.openaev.io/latest/deployment/ecosystem/executors/#tanium-agent";
  private static final String TANIUM_EXECUTOR_BACKGROUND_COLOR = "#E03E41";

  @QualifiedComponent(identifier = TANIUM_EXECUTOR_NAME)
  private TaniumExecutorContextService taniumExecutorContextService;

  private TaniumExecutorService taniumExecutorService;
  private TaniumGarbageCollectorService taniumGarbageCollectorService;

  private TaniumExecutorConfig config;
  private TaniumExecutorClient client;
  private final AgentService agentService;
  private final EndpointService endpointService;
  private final AssetGroupService assetGroupService;
  private final ExecutorService executorService;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final ThreadPoolTaskScheduler taskScheduler;
  private final ConnectorInstanceService connectorInstanceService;
  private final HttpClientFactory httpClientFactory;
  private final BaseIntegrationConfigurationBuilder baseIntegrationConfigurationBuilder;
  private final OpenAEVConfig openAEVConfig;
  private final TenantScopedTransaction tenantTx;

  private final List<ScheduledFuture<?>> timers = new ArrayList<>();

  public TaniumExecutorIntegration(
      ConnectorInstance connectorInstance,
      ConnectorInstanceService connectorInstanceService,
      String tenantId,
      EndpointService endpointService,
      AgentService agentService,
      AssetGroupService assetGroupService,
      EnterpriseEditionService enterpriseEditionService,
      LicenseCacheManager licenseCacheManager,
      ComponentRequestEngine componentRequestEngine,
      ExecutorService executorService,
      ThreadPoolTaskScheduler taskScheduler,
      BaseIntegrationConfigurationBuilder baseIntegrationConfigurationBuilder,
      HttpClientFactory httpClientFactory,
      OpenAEVConfig openAEVConfig,
      TenantScopedTransaction tenantTx) {
    super(componentRequestEngine, connectorInstance, connectorInstanceService, tenantId);
    this.endpointService = endpointService;
    this.agentService = agentService;
    this.assetGroupService = assetGroupService;
    this.enterpriseEditionService = enterpriseEditionService;
    this.licenseCacheManager = licenseCacheManager;
    this.executorService = executorService;
    this.taskScheduler = taskScheduler;
    this.connectorInstanceService = connectorInstanceService;
    this.httpClientFactory = httpClientFactory;
    this.baseIntegrationConfigurationBuilder = baseIntegrationConfigurationBuilder;
    this.openAEVConfig = openAEVConfig;
    this.tenantTx = tenantTx;

    // Refresh the context to get the config
    try {
      refresh();
    } catch (Exception e) {
      log.error("Error during initialization of the Tanium Executor", e);
      throw new ExecutorException(
          e, "Error during initialization of the Executor", TANIUM_EXECUTOR_NAME);
    }
  }

  @Override
  protected void innerStart() throws Exception {
    String executorId =
        connectorInstanceService.getConnectorInstanceConfigurationsByIdAndKey(
            getConnectorInstance().getId(), ConnectorType.EXECUTOR.getIdKeyName());
    String executorName =
        ofNullable(
                connectorInstanceService.getConnectorInstanceConfigurationsByIdAndKey(
                    getConnectorInstance().getId(), "EXECUTOR_NAME"))
            .orElseThrow(
                () ->
                    new ExecutorException(
                        "EXECUTOR_NAME configuration is required for the Executor",
                        getConnectorInstance().getId()));

    Executor executor =
        executorService.register(
            getTenantId(),
            executorId,
            TANIUM_EXECUTOR_TYPE,
            executorName,
            TANIUM_EXECUTOR_DOCUMENTATION_LINK,
            TANIUM_EXECUTOR_BACKGROUND_COLOR,
            getClass().getResourceAsStream("/img/icon-tanium.png"),
            getClass().getResourceAsStream("/img/banner-tanium.png"),
            new String[] {
              Endpoint.PLATFORM_TYPE.Windows.name(),
              Endpoint.PLATFORM_TYPE.Linux.name(),
              Endpoint.PLATFORM_TYPE.MacOS.name()
            });

    client = new TaniumExecutorClient(config, httpClientFactory);
    taniumExecutorContextService =
        new TaniumExecutorContextService(
            enterpriseEditionService,
            licenseCacheManager,
            config,
            client,
            executorService,
            openAEVConfig);
    taniumExecutorService =
        new TaniumExecutorService(
            executor,
            client,
            config,
            endpointService,
            agentService,
            assetGroupService,
            tenantTx,
            executorService);
    taniumGarbageCollectorService =
        new TaniumGarbageCollectorService(
            config, taniumExecutorContextService, agentService, executor, tenantTx);

    timers.add(
        taskScheduler.scheduleAtFixedRate(
            taniumExecutorService, Duration.ofSeconds(this.config.getApiRegisterInterval())));
    timers.add(
        taskScheduler.scheduleAtFixedRate(
            taniumGarbageCollectorService,
            Duration.ofHours(this.config.getCleanImplantInterval())));
  }

  @Override
  protected void refresh()
      throws JsonProcessingException,
          InvocationTargetException,
          NoSuchMethodException,
          InstantiationException,
          IllegalAccessException {
    this.config = baseIntegrationConfigurationBuilder.build(TaniumExecutorConfig.class);
    this.config.fromConnectorInstanceConfigurationSet(
        this.getConnectorInstance(), TaniumExecutorConfig.class);
  }

  @Override
  protected void innerStop() {
    timers.forEach(timer -> timer.cancel(true));
    timers.clear();
    if (taniumExecutorContextService != null) {
      taniumExecutorContextService.shutdown();
    }
  }
}

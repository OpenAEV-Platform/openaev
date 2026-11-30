package io.openaev.integration.impl.executors.sentinelone;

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
import io.openaev.executors.sentinelone.client.SentinelOneExecutorClient;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.service.SentinelOneExecutorContextService;
import io.openaev.executors.sentinelone.service.SentinelOneExecutorService;
import io.openaev.executors.sentinelone.service.SentinelOneGarbageCollectorService;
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
import org.springframework.scheduling.support.CronTrigger;

@Slf4j
public class SentinelOneExecutorIntegration extends Integration {
  public static final String SENTINELONE_EXECUTOR_DEFAULT_ID =
      "b586bc98-839c-45bd-b9e4-c10830ebfefa";
  public static final String SENTINELONE_EXECUTOR_TYPE = "openaev_sentinelone_executor";
  public static final String SENTINELONE_EXECUTOR_NAME = "SentinelOne";
  private static final String SENTINELONE_EXECUTOR_DOCUMENTATION_LINK =
      "https://docs.openaev.io/latest/deployment/ecosystem/executors/#sentinelone-agent";
  private static final String SENTINELONE_EXECUTOR_BACKGROUND_COLOR = "#6001FC";

  @QualifiedComponent(identifier = SENTINELONE_EXECUTOR_NAME)
  private SentinelOneExecutorContextService sentinelOneExecutorContextService;

  private SentinelOneExecutorService sentinelOneExecutorService;
  private SentinelOneGarbageCollectorService sentinelOneGarbageCollectorService;

  private SentinelOneExecutorConfig config;
  private SentinelOneExecutorClient client;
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

  public SentinelOneExecutorIntegration(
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
      log.error("Error during initialization of the SentinelOne Executor", e);
      throw new ExecutorException(
          e, "Error during initialization of the Executor", SENTINELONE_EXECUTOR_NAME);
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
            SENTINELONE_EXECUTOR_TYPE,
            executorName,
            SENTINELONE_EXECUTOR_DOCUMENTATION_LINK,
            SENTINELONE_EXECUTOR_BACKGROUND_COLOR,
            getClass().getResourceAsStream("/img/icon-sentinelone.png"),
            getClass().getResourceAsStream("/img/banner-sentinelone.png"),
            new String[] {
              Endpoint.PLATFORM_TYPE.Windows.name(),
              Endpoint.PLATFORM_TYPE.Linux.name(),
              Endpoint.PLATFORM_TYPE.MacOS.name()
            });

    client = new SentinelOneExecutorClient(config, httpClientFactory);
    sentinelOneExecutorContextService =
        new SentinelOneExecutorContextService(
            config,
            client,
            enterpriseEditionService,
            licenseCacheManager,
            executorService,
            openAEVConfig);
    sentinelOneExecutorService =
        new SentinelOneExecutorService(
            executor,
            client,
            endpointService,
            agentService,
            assetGroupService,
            tenantTx,
            executorService);

    sentinelOneGarbageCollectorService =
        new SentinelOneGarbageCollectorService(
            config, sentinelOneExecutorContextService, agentService, executor, tenantTx);

    timers.add(
        taskScheduler.scheduleAtFixedRate(
            sentinelOneExecutorService, Duration.ofSeconds(this.config.getApiRegisterInterval())));
    // schedule() returns null if the scheduler is already shut down
    ofNullable(
            taskScheduler.schedule(
                sentinelOneGarbageCollectorService, resolveCleanImplantTrigger(executorName)))
        .ifPresent(timers::add);
  }

  /** Cron rather than fixed rate: a cleanup task competing with injects makes them time out. */
  private CronTrigger resolveCleanImplantTrigger(String executorName) {
    String cron = this.config.getCleanImplantCron();
    if (cron != null && !cron.isBlank()) {
      try {
        return new CronTrigger(cron);
      } catch (IllegalArgumentException e) {
        log.warn(
            "Invalid EXECUTOR_SENTINELONE_CLEAN_IMPLANT_CRON '{}' for executor {}, falling back to"
                + " default '{}'",
            cron,
            executorName,
            SentinelOneExecutorConfig.DEFAULT_CLEAN_IMPLANT_CRON,
            e);
      }
    }
    return new CronTrigger(SentinelOneExecutorConfig.DEFAULT_CLEAN_IMPLANT_CRON);
  }

  @Override
  protected void refresh()
      throws JsonProcessingException,
          InvocationTargetException,
          NoSuchMethodException,
          InstantiationException,
          IllegalAccessException {
    this.config = baseIntegrationConfigurationBuilder.build(SentinelOneExecutorConfig.class);
    this.config.fromConnectorInstanceConfigurationSet(
        this.getConnectorInstance(), SentinelOneExecutorConfig.class);
  }

  @Override
  protected void innerStop() {
    timers.forEach(timer -> timer.cancel(true));
    timers.clear();
    if (sentinelOneExecutorContextService != null) {
      sentinelOneExecutorContextService.shutdown();
    }
  }
}

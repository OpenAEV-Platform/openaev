package io.openaev.integration.impl.executors.openaev;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.ConnectorInstance;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.executors.openaev.service.OpenAEVExecutorContextService;
import io.openaev.integration.ComponentRequestEngine;
import io.openaev.integration.Integration;
import io.openaev.integration.annotation.QualifiedComponent;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.connector_instances.ConnectorInstanceService;

public class OpenAEVExecutorIntegration extends Integration {
  private final AssetAgentJobRepository assetAgentJobRepository;

  public static final String OPENAEV_EXECUTOR_ID = "2f9a0936-c327-4e95-b406-d161d32a2501";
  public static final String OPENAEV_EXECUTOR_TYPE = "openaev_agent";
  public static final String OPENAEV_EXECUTOR_NAME = "OpenAEV Agent";
  public static final String OPENAEV_EXECUTOR_DOCUMENTATION_LINK =
      "https://docs.openaev.io/latest/usage/openaev-agent/";
  public static final String OPENAEV_EXECUTOR_BACKGROUND_COLOR = "#001BDB";

  @QualifiedComponent(identifier = OPENAEV_EXECUTOR_NAME)
  private OpenAEVExecutorContextService openAEVExecutorContextService;

  private final AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  private final OpenAEVConfig openAEVConfig;
  private final PreviewFeatureService previewFeatureService;

  public OpenAEVExecutorIntegration(
      ConnectorInstance connectorInstance,
      ConnectorInstanceService connectorInstanceService,
      String tenantId,
      AssetAgentJobRepository assetAgentJobRepository,
      ComponentRequestEngine componentRequestEngine,
      AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService,
      OpenAEVConfig openAEVConfig,
      PreviewFeatureService previewFeatureService) {
    super(componentRequestEngine, connectorInstance, connectorInstanceService, tenantId);
    this.assetAgentJobRepository = assetAgentJobRepository;
    this.agentServiceAccountPrivilegeService = agentServiceAccountPrivilegeService;
    this.openAEVConfig = openAEVConfig;
    this.previewFeatureService = previewFeatureService;
  }

  @Override
  protected void innerStart() throws Exception {

    this.openAEVExecutorContextService =
        new OpenAEVExecutorContextService(
            assetAgentJobRepository,
            agentServiceAccountPrivilegeService,
            openAEVConfig,
            previewFeatureService);
  }

  @Override
  protected void refresh() throws Exception {
    // Nothing to refresh from DB
  }

  @Override
  protected void innerStop() {
    // it is not possible to stop this integration
  }
}

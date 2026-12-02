package io.openaev.executors.tanium.service;

import static io.openaev.executors.ExecutorHelper.replaceArgs;
import static io.openaev.integration.impl.executors.tanium.TaniumExecutorIntegration.TANIUM_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.tanium.client.TaniumExecutorClient;
import io.openaev.executors.tanium.config.TaniumExecutorConfig;
import io.openaev.executors.tanium.model.TaniumAction;
import java.util.*;
import java.util.regex.Matcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service(TaniumExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class TaniumExecutorContextService extends BatchExecutorContextService<TaniumAction> {

  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final TaniumExecutorConfig taniumExecutorConfig;
  private final TaniumExecutorClient taniumExecutorClient;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;
  public static final String SERVICE_NAME = TANIUM_EXECUTOR_NAME;

  @Override
  protected void checkLicense(InjectStatus injectStatus) {
    enterpriseEditionService.throwEEExecutorService(
        licenseCacheManager.getEnterpriseEditionInfo(), SERVICE_NAME, injectStatus);
  }

  @Override
  protected TaniumAction newAction(Inject inject, Injector injector, Agent agent, String token) {
    Endpoint endpoint = (Endpoint) agent.getAsset();
    TaniumAction action = new TaniumAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (endpoint.getPlatform() == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptId(this.taniumExecutorConfig.getWindowsPackageId());
      action.setCommandEncoded(
          getWindowsCommand(injector, inject, agent, endpoint.getArch(), token));
    } else {
      action.setScriptId(this.taniumExecutorConfig.getUnixPackageId());
      action.setCommandEncoded(
          getUnixCommand(
              injector, inject, agent, endpoint.getPlatform(), endpoint.getArch(), token));
    }
    return action;
  }

  // Implant cleanup, tied to no inject: a send failure is only logged.
  public void executeActions(List<TaniumAction> actions) {
    dispatch(actions);
  }

  @Override
  protected Optional<String> send(TaniumAction action) {
    this.taniumExecutorClient.executeAction(
        action.getAgentExternalReference(), action.getScriptId(), action.getCommandEncoded());
    return Optional.empty();
  }

  @Override
  protected String agentReference(TaniumAction action) {
    return action.getAgentExternalReference();
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
  }

  @Override
  protected Integer batchSize() {
    return this.taniumExecutorConfig.getApiBatchExecutionActionPagination();
  }

  private String getWindowsCommand(
      Injector injector, Inject inject, Agent agent, Endpoint.PLATFORM_ARCH arch, String token) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    String executorCommandKey = Endpoint.PLATFORM_TYPE.Windows.name() + "." + arch.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    command =
        replaceArgs(
            Endpoint.PLATFORM_TYPE.Windows,
            command,
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
    command =
        command.replaceFirst(
            "\\$?x=.+location=.+;\\[Environment]::CurrentDirectory",
            Matcher.quoteReplacement(implantLocation));
    return Base64.getEncoder().encodeToString(command.getBytes());
  }

  private String getUnixCommand(
      Injector injector,
      Inject inject,
      Agent agent,
      Endpoint.PLATFORM_TYPE platform,
      Endpoint.PLATFORM_ARCH arch,
      String token) {
    String implantLocation =
        "location="
            + ExecutorHelper.IMPLANT_LOCATION_UNIX
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + ";mkdir -p $location;filename=";
    String executorCommandKey = platform.name() + "." + arch.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    command =
        replaceArgs(
            platform,
            command,
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
    command =
        command.replaceFirst(
            "\\$?x=.+location=.+;filename=", Matcher.quoteReplacement(implantLocation));
    return Base64.getEncoder().encodeToString(command.getBytes());
  }
}

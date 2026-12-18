package io.openaev.executors.sentinelone.service;

import static io.openaev.executors.ExecutorHelper.replaceArgs;
import static io.openaev.integration.impl.executors.sentinelone.SentinelOneExecutorIntegration.SENTINELONE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.executors.ActionState;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.sentinelone.client.SentinelOneExecutorClient;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.model.SentinelOneAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service(SentinelOneExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class SentinelOneExecutorContextService
    extends BatchExecutorContextService<SentinelOneAction> {
  public static final String SERVICE_NAME = SENTINELONE_EXECUTOR_NAME;
  private static final Map<String, ActionState> STATES =
      Map.of(
          "completed", ActionState.ENDED,
          "partially_completed", ActionState.ENDED,
          "failed", ActionState.NOT_RUN,
          "canceled", ActionState.NOT_RUN,
          "expired", ActionState.NOT_RUN);

  private final SentinelOneExecutorConfig config;
  private final SentinelOneExecutorClient client;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  // -- ACTION --

  @Override
  protected SentinelOneAction newAction(
      Injector injector, Inject inject, Agent agent, String token, String injectAuthorisation) {
    Endpoint endpoint = (Endpoint) agent.getAsset();
    String arch = endpoint.getArch().name();
    SentinelOneAction action = new SentinelOneAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (endpoint.getPlatform() == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptId(this.config.getWindowsScriptId());
      action.setCommandEncoded(
          getWindowsCommand(injector, inject, agent, arch, token, injectAuthorisation));
    } else {
      action.setScriptId(this.config.getUnixScriptId());
      action.setCommandEncoded(
          getUnixCommand(
              endpoint.getPlatform(), injector, inject, agent, arch, token, injectAuthorisation));
    }
    return action;
  }

  @Override
  protected Optional<String> send(SentinelOneAction action) {
    return this.client.executeScript(
        action.getAgentExternalReference(), action.getScriptId(), action.getCommandEncoded());
  }

  // A task SentinelOne does not know holds nothing: the device is free.
  @Override
  protected ActionStatus actionStatus(String taskId) {
    return client
        .scriptStatus(taskId)
        .map(status -> ActionStatus.of(status, STATES))
        .orElse(ActionStatus.ENDED);
  }

  @Override
  protected String deviceId(SentinelOneAction action) {
    return action.getAgentExternalReference();
  }

  // -- SETTINGS --

  @Override
  protected String executorName() {
    return SERVICE_NAME;
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
  }

  @Override
  protected Integer batchSize() {
    return this.config.getApiBatchExecutionActionPagination();
  }

  // -- COMMAND --

  private String getWindowsCommand(
      Injector injector,
      Inject inject,
      Agent agent,
      String arch,
      String token,
      String injectAuthorisation) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    Endpoint.PLATFORM_TYPE platform = Endpoint.PLATFORM_TYPE.Windows;
    String executorCommandKey = platform.name() + "." + arch;
    String command = injector.getExecutorCommands().get(executorCommandKey);
    command =
        replaceArgs(
            platform,
            command,
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            injectAuthorisation,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
    command =
        command.replaceFirst(
            "\\$?x=.+location=.+;\\[Environment]::CurrentDirectory",
            Matcher.quoteReplacement(implantLocation));
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE));
  }

  private String getUnixCommand(
      Endpoint.PLATFORM_TYPE platform,
      Injector injector,
      Inject inject,
      Agent agent,
      String arch,
      String token,
      String injectAuthorisation) {
    String implantLocation =
        "location="
            + ExecutorHelper.IMPLANT_LOCATION_UNIX
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + ";mkdir -p $location;filename=";
    String executorCommandKey = platform.name() + "." + arch;
    String command = injector.getExecutorCommands().get(executorCommandKey);
    command =
        replaceArgs(
            platform,
            command,
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            injectAuthorisation,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
    command =
        command.replaceFirst(
            "\\$?x=.+location=.+;filename=", Matcher.quoteReplacement(implantLocation));
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
  }
}

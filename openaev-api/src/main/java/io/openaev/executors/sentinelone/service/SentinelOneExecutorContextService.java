package io.openaev.executors.sentinelone.service;

import static io.openaev.executors.ExecutorHelper.replaceArgs;
import static io.openaev.integration.impl.executors.sentinelone.SentinelOneExecutorIntegration.SENTINELONE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.sentinelone.client.SentinelOneExecutorClient;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.model.SentinelOneAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service(SentinelOneExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
@Slf4j
public class SentinelOneExecutorContextService
    extends BatchExecutorContextService<SentinelOneAction> {
  public static final String SERVICE_NAME = SENTINELONE_EXECUTOR_NAME;
  private static final Set<String> ENDED_STATUSES =
      Set.of("completed", "partially_completed", "failed");
  private static final Set<String> NOT_RUN_STATUSES = Set.of("canceled", "expired");

  private final SentinelOneExecutorConfig config;
  private final SentinelOneExecutorClient client;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  // -- ACTION --

  @Override
  protected SentinelOneAction newAction(
      Injector injector, Inject inject, Agent agent, String token) {
    Endpoint endpoint = (Endpoint) agent.getAsset();
    String arch = endpoint.getArch().name();
    SentinelOneAction action = new SentinelOneAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (endpoint.getPlatform() == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptId(this.config.getWindowsScriptId());
      action.setCommandEncoded(getWindowsCommand(injector, inject, agent, arch, token));
    } else {
      action.setScriptId(this.config.getUnixScriptId());
      action.setCommandEncoded(
          getUnixCommand(endpoint.getPlatform(), injector, inject, agent, arch, token));
    }
    return action;
  }

  @Override
  protected Optional<String> send(SentinelOneAction action) {
    return this.client.executeScript(
        action.getAgentExternalReference(), action.getScriptId(), action.getCommandEncoded());
  }

  // A failed script may still have run the payload: the implant report decides.
  @Override
  protected boolean isFinished(String taskId) {
    Optional<String> status;
    try {
      status = this.client.scriptStatus(taskId);
    } catch (ExecutorRefusedException e) {
      log.warn(
          "Cannot follow SentinelOne task {}, the next script goes now: {}",
          taskId,
          e.getMessage());
      return true;
    }
    if (status.filter(NOT_RUN_STATUSES::contains).isPresent()) {
      throw new ExecutorRefusedException(
          "script task ended " + status.get() + ", the payload did not run", taskId, SERVICE_NAME);
    }
    return status.map(ENDED_STATUSES::contains).orElse(true);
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
      Injector injector, Inject inject, Agent agent, String arch, String token) {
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
      String token) {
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

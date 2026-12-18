package io.openaev.executors.paloaltocortex.service;

import static io.openaev.executors.ExecutorHelper.*;
import static io.openaev.integration.impl.executors.paloaltocortex.PaloAltoCortexExecutorIntegration.PALOALTOCORTEX_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.paloaltocortex.client.PaloAltoCortexExecutorClient;
import io.openaev.executors.paloaltocortex.config.PaloAltoCortexExecutorConfig;
import io.openaev.executors.paloaltocortex.model.PaloAltoCortexAction;
import io.openaev.executors.paloaltocortex.model.PaloAltoCortexCommand;
import io.openaev.executors.paloaltocortex.model.PaloAltoCortexCommandList;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service(PaloAltoCortexExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class PaloAltoCortexExecutorContextService
    extends BatchExecutorContextService<PaloAltoCortexAction> {
  public static final String SERVICE_NAME = PALOALTOCORTEX_EXECUTOR_NAME;

  private final PaloAltoCortexExecutorConfig config;
  private final PaloAltoCortexExecutorClient client;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  // -- ACTION --

  @Override
  protected PaloAltoCortexAction newAction(
      Injector injector, Inject inject, Agent agent, String token, String injectAuthorisation) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    PaloAltoCortexAction action = new PaloAltoCortexAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (platform == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptId(this.config.getWindowsScriptUid());
      action.setCommandWindows(
          getWindowsCommand(injector, inject, agent, token, injectAuthorisation));
    } else {
      action.setScriptId(this.config.getUnixScriptUid());
      action.setCommandUnix(
          getUnixCommand(injector, inject, agent, platform, token, injectAuthorisation));
    }
    return action;
  }

  @Override
  protected Optional<String> send(PaloAltoCortexAction action) {
    this.client.executeScript(
        action.getAgentExternalReference(),
        action.getScriptId(),
        action.getCommandWindows() != null ? action.getCommandWindows() : action.getCommandUnix());
    return Optional.empty();
  }

  @Override
  protected String deviceId(PaloAltoCortexAction action) {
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

  private PaloAltoCortexCommandList getWindowsCommand(
      Injector injector, Inject inject, Agent agent, String token, String injectAuthorisation) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    String executorCommandKey =
        PALOALTOCORTEX_EXECUTOR_NAME
            + "."
            + Endpoint.PLATFORM_TYPE.Windows.name()
            + "."
            + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // Cortex does not give the architecture: the command finds it on the device first.
    command =
        WINDOWS_ARCH
            + command.replace(
                Endpoint.PLATFORM_ARCH.x86_64.name(),
                // The backtick stops PowerShell from reading "?" as part of the variable name
                ARCH_VARIABLE + "`");
    command =
        replaceArgs(
            Endpoint.PLATFORM_TYPE.Windows,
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
    PaloAltoCortexCommandList commandWindows = new PaloAltoCortexCommandList();
    commandWindows.setCommands_list(
        List.of(
            POWERSHELL_CMD
                + Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE))));
    return commandWindows;
  }

  private PaloAltoCortexCommand getUnixCommand(
      Injector injector,
      Inject inject,
      Agent agent,
      Endpoint.PLATFORM_TYPE platform,
      String token,
      String injectAuthorisation) {
    String implantLocation =
        "location="
            + ExecutorHelper.IMPLANT_LOCATION_UNIX
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + ";mkdir -p $location;filename=";
    String executorCommandKey = platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // Cortex does not give the architecture: the command finds it on the device first.
    command = UNIX_ARCH + command.replace(Endpoint.PLATFORM_ARCH.x86_64.name(), ARCH_VARIABLE);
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
    PaloAltoCortexCommand commandUnix = new PaloAltoCortexCommand();
    commandUnix.setCommand(Base64.getEncoder().encodeToString(command.getBytes()));
    return commandUnix;
  }
}

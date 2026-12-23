package io.openaev.executors.crowdstrike.service;

import static io.openaev.executors.ExecutorHelper.*;
import static io.openaev.integration.impl.executors.crowdstrike.CrowdStrikeExecutorIntegration.CROWDSTRIKE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.crowdstrike.client.CrowdStrikeExecutorClient;
import io.openaev.executors.crowdstrike.config.CrowdStrikeExecutorConfig;
import io.openaev.executors.crowdstrike.model.CrowdStrikeAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service(CrowdStrikeExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class CrowdStrikeExecutorContextService
    extends BatchExecutorContextService<CrowdStrikeAction> {
  public static final String SERVICE_NAME = CROWDSTRIKE_EXECUTOR_NAME;

  private final CrowdStrikeExecutorConfig config;
  private final CrowdStrikeExecutorClient client;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  // -- ACTION --

  @Override
  protected CrowdStrikeAction newAction(
      Injector injector, Inject inject, Agent agent, String token, String injectAuthorisation) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    CrowdStrikeAction action = new CrowdStrikeAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (platform == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptName(this.config.getWindowsScriptName());
      action.setCommandEncoded(
          getWindowsCommand(injector, inject, agent, token, injectAuthorisation));
    } else {
      action.setScriptName(this.config.getUnixScriptName());
      action.setCommandEncoded(
          getUnixCommand(platform, injector, inject, agent, token, injectAuthorisation));
    }
    return action;
  }

  @Override
  protected Optional<String> send(CrowdStrikeAction action) {
    this.client.executeAction(
        action.getAgentExternalReference(), action.getScriptName(), action.getCommandEncoded());
    return Optional.empty();
  }

  @Override
  protected String deviceId(CrowdStrikeAction action) {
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
      Injector injector, Inject inject, Agent agent, String token, String injectAuthorisation) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    Endpoint.PLATFORM_TYPE platform = Endpoint.PLATFORM_TYPE.Windows;
    String executorCommandKey = platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // CrowdStrike does not give the architecture: the command finds it on the device first.
    command =
        WINDOWS_ARCH
            + command.replace(
                Endpoint.PLATFORM_ARCH.x86_64.name(),
                // The backtick stops PowerShell from reading "?" as part of the variable name
                ARCH_VARIABLE + "`");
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
    // CrowdStrike does not give the architecture: the command finds it on the device first.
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
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
  }
}

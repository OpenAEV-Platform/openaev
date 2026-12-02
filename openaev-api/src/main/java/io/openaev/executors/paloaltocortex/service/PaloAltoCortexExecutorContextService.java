package io.openaev.executors.paloaltocortex.service;

import static io.openaev.executors.ExecutorHelper.*;
import static io.openaev.integration.impl.executors.paloaltocortex.PaloAltoCortexExecutorIntegration.PALOALTOCORTEX_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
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
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  @Override
  protected void checkLicense(InjectStatus injectStatus) {
    enterpriseEditionService.throwEEExecutorService(
        licenseCacheManager.getEnterpriseEditionInfo(), SERVICE_NAME, injectStatus);
  }

  @Override
  protected PaloAltoCortexAction newAction(
      Inject inject, Injector injector, Agent agent, String token) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    PaloAltoCortexAction action = new PaloAltoCortexAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (platform == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptId(this.config.getWindowsScriptUid());
      action.setCommandWindows(getWindowsCommand(injector, inject, agent, token));
    } else {
      action.setScriptId(this.config.getUnixScriptUid());
      action.setCommandUnix(getUnixCommand(injector, inject, agent, platform, token));
    }
    return action;
  }

  // Implant cleanup, tied to no inject: a send failure is only logged.
  public void executeActions(List<PaloAltoCortexAction> actions) {
    dispatch(actions);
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
  protected String agentReference(PaloAltoCortexAction action) {
    return action.getAgentExternalReference();
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
  }

  @Override
  protected Integer batchSize() {
    return this.config.getApiBatchExecutionActionPagination();
  }

  private PaloAltoCortexCommandList getWindowsCommand(
      Injector injector, Inject inject, Agent agent, String token) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    // x86_64 by default in the register because CS API doesn't provide the platform architecture
    // (we update this when the download implant script is launched on the endpoint)
    String executorCommandKey =
        PALOALTOCORTEX_EXECUTOR_NAME
            + "."
            + Endpoint.PLATFORM_TYPE.Windows.name()
            + "."
            + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // The default command to download the openaev implant and execute the attack is modified for
    // Cortex
    // - WINDOWS_ARCH: Cortex doesn't know the endpoint architecture so we include it to get the
    // architecture before downloading the implant and we replace the default x86_64 put before
    command =
        WINDOWS_ARCH
            + command.replace(
                Endpoint.PLATFORM_ARCH.x86_64.name(),
                ARCH_VARIABLE + "`"); // Specific for Windows to escape the ? right after in the URL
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
      String token) {
    String implantLocation =
        "location="
            + ExecutorHelper.IMPLANT_LOCATION_UNIX
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + ";mkdir -p $location;filename=";
    // x86_64 by default in the register because CS API doesn't provide the platform architecture
    // (we update this when the download implant script is launched on the endpoint)
    String executorCommandKey = platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // The default command to download the openaev implant and execute the attack is modified for
    // Cortex
    // - UNIX_ARCH: Cortex doesn't know the endpoint architecture so we include it to get the
    // architecture before downloading the implant and we replace the default x86_64 put before
    command = UNIX_ARCH + command.replace(Endpoint.PLATFORM_ARCH.x86_64.name(), ARCH_VARIABLE);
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
    PaloAltoCortexCommand commandUnix = new PaloAltoCortexCommand();
    commandUnix.setCommand(Base64.getEncoder().encodeToString(command.getBytes()));
    return commandUnix;
  }
}

package io.openaev.executors.crowdstrike.service;

import static io.openaev.executors.ExecutorHelper.*;
import static io.openaev.integration.impl.executors.crowdstrike.CrowdStrikeExecutorIntegration.CROWDSTRIKE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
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

  private final CrowdStrikeExecutorConfig crowdStrikeExecutorConfig;
  private final CrowdStrikeExecutorClient crowdStrikeExecutorClient;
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
  protected CrowdStrikeAction newAction(
      Inject inject, Injector injector, Agent agent, String token) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    CrowdStrikeAction action = new CrowdStrikeAction();
    action.setAgentExternalReference(agent.getExternalReference());
    if (platform == Endpoint.PLATFORM_TYPE.Windows) {
      action.setScriptName(this.crowdStrikeExecutorConfig.getWindowsScriptName());
      action.setCommandEncoded(getWindowsCommand(injector, inject, agent, token));
    } else {
      action.setScriptName(this.crowdStrikeExecutorConfig.getUnixScriptName());
      action.setCommandEncoded(getUnixCommand(platform, injector, inject, agent, token));
    }
    return action;
  }

  // Implant cleanup, tied to no inject: a send failure is only logged.
  public void executeActions(List<CrowdStrikeAction> actions) {
    dispatch(actions);
  }

  @Override
  protected Optional<String> send(CrowdStrikeAction action) {
    this.crowdStrikeExecutorClient.executeAction(
        action.getAgentExternalReference(), action.getScriptName(), action.getCommandEncoded());
    return Optional.empty();
  }

  @Override
  protected String agentReference(CrowdStrikeAction action) {
    return action.getAgentExternalReference();
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
  }

  @Override
  protected Integer batchSize() {
    return this.crowdStrikeExecutorConfig.getApiBatchExecutionActionPagination();
  }

  private String getWindowsCommand(Injector injector, Inject inject, Agent agent, String token) {
    String implantLocation =
        "$location="
            + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + "\";md $location -ea 0;[Environment]::CurrentDirectory";
    Endpoint.PLATFORM_TYPE platform = Endpoint.PLATFORM_TYPE.Windows;
    // x86_64 by default in the register because CS API doesn't provide the platform architecture
    // (we update this when the download implant script is launched on the endpoint)
    String executorCommandKey = platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    // The default command to download the openaev implant and execute the attack is modified for
    // CS
    // - WINDOWS_ARCH: CS doesn't know the endpoint architecture so we include it to get the
    // architecture before downloading the implant and we replace the default x86_64 put before
    command =
        WINDOWS_ARCH
            + command.replace(
                Endpoint.PLATFORM_ARCH.x86_64.name(),
                ARCH_VARIABLE + "`"); // Specific for Windows to escape the ? right after in the URL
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
    // The default command to download the openaev implant and execute the attack is modified for CS
    // - UNIX_ARCH: CS doesn't know the endpoint architecture so we include it to get the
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
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
  }
}

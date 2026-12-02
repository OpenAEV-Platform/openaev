package io.openaev.executors.mde.service;

import static io.openaev.executors.ExecutorHelper.UNIX_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.executors.ExecutorHelper.WINDOWS_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.edr.ArchSource;
import io.openaev.executors.edr.ImplantCommand;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Sends the implant through MDE Live Response. MDE runs one Live Response session per machine, so
 * the next action of a machine leaves only once MDE ended the previous one.
 */
@Service(MdeExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class MdeExecutorContextService extends BatchExecutorContextService<MdeAction> {

  public static final String SERVICE_NAME = MDE_EXECUTOR_NAME;
  // Windows uses the scheduled-task launch: MDE Live Response terminates the session process tree
  // on teardown, so the implant must run from a detached SYSTEM task to report its traces.
  private static final ImplantCommand IMPLANT_COMMAND =
      new ImplantCommand(ArchSource.ENDPOINT, MDE_EXECUTOR_NAME);

  // MDE allows 10 Live Response calls per minute.
  private static final Duration BATCH_INTERVAL = Duration.ofMinutes(1);

  private static final Set<String> TERMINAL_STATUSES =
      Set.of("Succeeded", "Failed", "Cancelled", "TimeOut");
  private static final Set<String> FAILED_STATUSES = Set.of("Failed", "Cancelled", "TimeOut");

  private final MdeExecutorConfig mdeExecutorConfig;
  private final MdeExecutorClient mdeExecutorClient;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  @Override
  protected void checkLicense(InjectStatus injectStatus) {
    enterpriseEditionService.throwEEExecutorService(
        licenseCacheManager.getEnterpriseEditionInfo(), SERVICE_NAME, injectStatus);
  }

  // The OpenAEV agent id goes to --agent-id for the callback; MDE targets the device id in send.
  @Override
  protected MdeAction newAction(Inject inject, Injector injector, Agent agent, String token) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    boolean windows = platform == Endpoint.PLATFORM_TYPE.Windows;
    // Self-clean stale implant/payload dirs (>24h) in the inject's own Live Response session.
    String command =
        (windows ? WINDOWS_CLEAN_PAYLOADS_COMMAND : UNIX_CLEAN_PAYLOADS_COMMAND)
            + ";"
            + IMPLANT_COMMAND.build(openAEVConfig, injector, inject, agent, platform, token);
    MdeAction action = new MdeAction();
    action.setAgent(agent);
    action.setScriptName(
        windows ? mdeExecutorConfig.getWindowsScriptName() : mdeExecutorConfig.getUnixScriptName());
    // Live Response runs it with Invoke-Expression, not -EncodedCommand: UTF-8, not UTF-16LE.
    action.setCommandEncoded(
        Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8)));
    return action;
  }

  @Override
  protected Optional<String> send(MdeAction action) {
    return Optional.ofNullable(
        mdeExecutorClient.executeAction(
            agentReference(action), action.getScriptName(), action.getCommandEncoded()));
  }

  @Override
  protected boolean isFinished(String machineActionId) {
    String status = mdeExecutorClient.getMachineActionStatus(machineActionId);
    if (FAILED_STATUSES.contains(status)) {
      throw new ExecutorRefusedException(
          "Live Response action ended " + status + ", the payload did not run",
          machineActionId,
          SERVICE_NAME);
    }
    return TERMINAL_STATUSES.contains(status);
  }

  @Override
  protected String agentReference(MdeAction action) {
    return action.getAgent().getExternalReference();
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
  }

  @Override
  protected Integer batchSize() {
    return mdeExecutorConfig.getApiBatchExecutionActionPagination();
  }

  @Override
  protected int defaultBatchSize() {
    return MdeExecutorConfig.DEFAULT_API_BATCH_EXECUTION_ACTION_PAGINATION;
  }

  @Override
  protected Duration batchInterval() {
    return BATCH_INTERVAL;
  }
}

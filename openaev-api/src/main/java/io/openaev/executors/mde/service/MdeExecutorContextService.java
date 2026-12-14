package io.openaev.executors.mde.service;

import static io.openaev.executors.ExecutorHelper.UNIX_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.executors.ExecutorHelper.WINDOWS_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.edr.ImplantCommand;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAction;
import io.openaev.executors.mde.model.MdeMachineAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Sends the implant with MDE Live Response. MDE allows one session per machine, so a machine gets
 * its next action only once MDE finished the previous one.
 */
@Service(MdeExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class MdeExecutorContextService extends BatchExecutorContextService<MdeAction> {

  public static final String SERVICE_NAME = MDE_EXECUTOR_NAME;
  // The device finds its own architecture before the download. On Windows, MDE has its own
  // template, which starts the implant from a separate SYSTEM task: MDE kills every process of
  // its session when the session closes, and the implant would stop before its report.
  private static final ImplantCommand IMPLANT_COMMAND = new ImplantCommand(MDE_EXECUTOR_NAME);

  // MDE allows 10 Live Response calls per minute: one batch of 10 (the default size) per minute.
  private static final Duration BATCH_INTERVAL = Duration.ofMinutes(1);

  private static final Map<String, ActionState> STATES =
      Map.of(
          "Pending", ActionState.PENDING,
          "InProgress", ActionState.RUNNING,
          "Succeeded", ActionState.ENDED,
          "Failed", ActionState.NOT_RUN,
          "TimeOut", ActionState.NOT_RUN,
          "Cancelled", ActionState.NOT_RUN);

  private final MdeExecutorConfig config;
  private final MdeExecutorClient client;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

  // -- ACTION --

  // The implant gets the OpenAEV agent id; MDE reaches the device by its own id in send.
  @Override
  protected MdeAction newAction(Injector injector, Inject inject, Agent agent, String token) {
    Endpoint.PLATFORM_TYPE platform = ((Endpoint) agent.getAsset()).getPlatform();
    boolean isWindows = platform == Endpoint.PLATFORM_TYPE.Windows;
    // First removes the implant folders older than a day.
    String command =
        (isWindows ? WINDOWS_CLEAN_PAYLOADS_COMMAND : UNIX_CLEAN_PAYLOADS_COMMAND)
            + ";"
            + IMPLANT_COMMAND.build(openAEVConfig, injector, inject, agent, platform, token);
    MdeAction action = new MdeAction();
    action.setAgent(agent);
    action.setScriptName(isWindows ? config.getWindowsScriptName() : config.getUnixScriptName());
    // Live Response runs the command as it is, so it is encoded in UTF-8.
    action.setCommandEncoded(
        Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8)));
    return action;
  }

  @Override
  protected Optional<String> send(MdeAction action) {
    return Optional.ofNullable(
        client.executeAction(deviceId(action), action.getScriptName(), action.getCommandEncoded()));
  }

  @Override
  protected ActionStatus actionStatus(String actionId) {
    return ActionStatus.of(client.getMachineActionStatus(actionId), STATES);
  }

  @Override
  protected void cancel(String actionId) {
    client.cancelAtThreshold(actionId);
  }

  @Override
  protected String deviceId(MdeAction action) {
    return action.getAgent().getExternalReference();
  }

  // -- CLEAN --

  @Override
  protected List<OpenAction> openActions(String deviceId) {
    return client.openLiveResponseActions(deviceId).stream().map(this::toOpenAction).toList();
  }

  private OpenAction toOpenAction(MdeMachineAction action) {
    return new OpenAction(
        action.getId(),
        ActionStatus.of(action.getStatus(), STATES).state(),
        parseInstant(action.getCreationDateTimeUtc()),
        isStartedByOpenAev(action));
  }

  // Anyone can type the comment; only the App Registration has its requestor, when it is set.
  private boolean isStartedByOpenAev(MdeMachineAction action) {
    if (!MdeExecutorClient.PAYLOAD_EXECUTION_COMMENT.equals(action.getRequestorComment())) {
      return false;
    }
    String requestor = config.getRequestor();
    return requestor == null || requestor.isBlank() || requestor.equals(action.getRequestor());
  }

  // An unreadable date is never stale.
  private static Instant parseInstant(String value) {
    try {
      return value == null ? null : Instant.parse(value);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  @Override
  protected Duration staleActionAge() {
    Integer minutes = config.getStalePendingThresholdMinutes();
    return Duration.ofMinutes(
        minutes != null ? minutes : MdeExecutorConfig.DEFAULT_STALE_PENDING_THRESHOLD_MINUTES);
  }

  @Override
  protected void cancelStale(String actionId) {
    client.cancelStale(actionId);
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
    return config.getApiBatchExecutionActionPagination();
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

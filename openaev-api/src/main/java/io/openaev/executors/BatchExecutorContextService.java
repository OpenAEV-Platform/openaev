package io.openaev.executors;

import static io.openaev.utils.InjectUtils.injectorOf;

import com.google.common.annotations.VisibleForTesting;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Injector;
import io.openaev.executors.ActionQueue.Task;
import io.openaev.executors.ErrorTraceWriter.InjectAgent;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import org.hibernate.Hibernate;

/**
 * Sends the implant to the devices of an EDR. Each EDR only says how to build and send one action:
 * {@link ActionQueue} sends them, and {@link ErrorTraceWriter} writes an error on the inject when
 * one did not leave.
 */
public abstract class BatchExecutorContextService<A> extends ExecutorContextService {

  private static final Duration DEFAULT_BATCH_INTERVAL = Duration.ofSeconds(5);
  private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
  private static final Duration BUSY_WARNING = Duration.ofMinutes(2);
  private static final int DEFAULT_BATCH_SIZE = 100;
  private static final Set<Endpoint.PLATFORM_TYPE> SUPPORTED_PLATFORMS =
      Set.of(
          Endpoint.PLATFORM_TYPE.Windows,
          Endpoint.PLATFORM_TYPE.Linux,
          Endpoint.PLATFORM_TYPE.MacOS);

  private final ActionQueue<A> queue = new ActionQueue<>(this);

  record AgentAction<A>(Agent agent, A action) {}

  // -- LAUNCH: one action per agent of the inject --

  protected abstract String executorName();

  protected abstract ExecutorService executorService();

  /** Builds the action that runs the implant of this inject on one agent. */
  protected abstract A newAction(Injector injector, Inject inject, Agent agent, String token);

  @Override
  public final List<Agent> launchBatchExecutorSubprocess(
      Inject inject, InjectStatus injectStatus, Set<Agent> agents, String token) {
    executorService().checkLicense(executorName(), injectStatus);
    List<Agent> launched = new ArrayList<>(agents);
    // Hibernate does not always load the asset, even when it should.
    launched.forEach(agent -> agent.setAsset((Asset) Hibernate.unproxy(agent.getAsset())));
    launched = executorService().manageWithoutPlatformAgents(launched, injectStatus);
    Injector injector = injectorOf(inject);
    List<AgentAction<A>> actions = new ArrayList<>();
    for (Agent agent : launched) {
      if (SUPPORTED_PLATFORMS.contains(((Endpoint) agent.getAsset()).getPlatform())) {
        actions.add(new AgentAction<>(agent, newAction(injector, inject, agent, token)));
      }
    }
    dispatch(inject, actions);
    return launched;
  }

  // Every agent is launched with the batch.
  @Override
  public final void launchExecutorSubprocess(
      Inject inject, Endpoint assetEndpoint, Agent agent, String token) {}

  // -- DISPATCH: add the actions to the queue, with their time limit --

  /** Sends the implant of this inject: an error puts the agent in error on the inject. */
  final void dispatch(Inject inject, List<AgentAction<A>> actions) {
    String tenantId = inject.getTenant().getId();
    Instant deadline = executorService().getSendDeadline();
    List<Task<A>> tasks = new ArrayList<>();
    for (AgentAction<A> agentAction : actions) {
      InjectAgent injectAgent =
          new InjectAgent(tenantId, inject.getId(), agentAction.agent().getId());
      tasks.add(new Task<>(agentAction.action(), Optional.of(injectAgent), deadline));
    }
    queue.add(tasks);
  }

  /** Sends the implant cleanup: it belongs to no inject, so an error is only logged. */
  public final void dispatchCleanup(List<A> actions) {
    // Its time limit starts with its batch: a large fleet is cleaned to the end.
    Duration pacing = batchInterval().multipliedBy(actions.size() / effectiveBatchSize() + 1);
    Instant deadline = executorService().getSendDeadline().plus(pacing);
    queue.add(
        actions.stream()
            .map(action -> new Task<>(action, Optional.<InjectAgent>empty(), deadline))
            .toList());
  }

  // -- SEND: how the EDR sends one action and tells when it is done --

  /** Sends one action. Returns its EDR id when the device must finish it before the next one. */
  protected abstract Optional<String> send(A action);

  /** Where an action stands on its device. */
  protected enum ActionState {
    RUNNING,
    // The device has not picked it up: the payload never ran, so it is safe to cancel.
    PENDING,
    // Whether or not the payload ran: the implant report decides.
    ENDED,
    NOT_RUN
  }

  /** The state of an action, with the EDR status it was read from. */
  protected record ActionStatus(ActionState state, String edrStatus) {

    public static final ActionStatus ENDED = new ActionStatus(ActionState.ENDED, null);

    /** A missing status, or one not listed in the states, is still running. */
    public static ActionStatus of(String edrStatus, Map<String, ActionState> states) {
      ActionState state =
          edrStatus == null
              ? ActionState.RUNNING
              : states.getOrDefault(edrStatus, ActionState.RUNNING);
      return new ActionStatus(state, edrStatus);
    }
  }

  /**
   * Where the action stands. Throws {@link ExecutorRefusedException} when the EDR does not let us
   * read it: the device is then freed.
   */
  protected ActionStatus actionStatus(String actionId) {
    return ActionStatus.ENDED;
  }

  // Called for an inject action not finished at the deadline; nothing to do by default.
  protected void cancel(String actionId) {}

  /**
   * An EDR action that keeps a device busy. {@code openAev} is true when OpenAEV requested it: only
   * such an action may be cancelled, never a session a person opened.
   */
  protected record BusyAction(String id, String edrStatus, String since, boolean openAev) {}

  /**
   * The action that keeps the device of this action busy, when the EDR can tell it: often one
   * OpenAEV no longer follows (left by an earlier run or a restart). Empty by default.
   */
  protected Optional<BusyAction> busyAction(A action) {
    return Optional.empty();
  }

  /** Cancels an action found by {@link #busyAction}; nothing to do by default. */
  protected void cancelBusyAction(String actionId) {}

  /**
   * How long a send refused as busy is tried again before OpenAEV cancels what keeps the device
   * busy, then gives up. Empty by default: tried again until the inject execution threshold.
   */
  protected Optional<Duration> busyLimit() {
    return Optional.empty();
  }

  protected abstract String deviceId(A action);

  // -- PACE: batch size, time between batches and between tries --

  /**
   * The batch size set in the connector. {@code null} or less than 1 uses {@link
   * #defaultBatchSize()}: a missing setting is read as {@code null}.
   */
  protected abstract Integer batchSize();

  protected int defaultBatchSize() {
    return DEFAULT_BATCH_SIZE;
  }

  final int effectiveBatchSize() {
    Integer configured = batchSize();
    return configured != null && configured > 0 ? configured : defaultBatchSize();
  }

  protected Duration batchInterval() {
    return DEFAULT_BATCH_INTERVAL;
  }

  Duration retryDelay() {
    return RETRY_DELAY;
  }

  // After this long busy, the inject says why its agent waits.
  Duration busyWarning() {
    return BUSY_WARNING;
  }

  // -- LIFECYCLE --

  @Override
  public void shutdown() {
    queue.shutdown();
  }

  @VisibleForTesting
  public void setScheduler(ScheduledExecutorService scheduler) {
    queue.setScheduler(scheduler);
  }
}

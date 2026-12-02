package io.openaev.executors;

import static io.openaev.utils.InjectUtils.injectorOf;

import com.google.common.annotations.VisibleForTesting;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Injector;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.hibernate.Hibernate;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Sends the implant through an EDR API in paced batches, one action at a time per device.
 * Subclasses only say how to send one action and, when the EDR runs one action per device, when it
 * ended. A busy device ({@link ExecutorBusyException}) is retried until the inject execution
 * threshold, a failure that sent nothing is reported on the inject without stopping the rest of the
 * batch.
 */
@Slf4j
public abstract class BatchExecutorContextService<A> extends ExecutorContextService {

  private static final Duration DEFAULT_BATCH_INTERVAL = Duration.ofSeconds(5);
  private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
  private static final String NOT_SENT = "The payload could not be sent: ";
  // Of a failure report the database or the queue could not take.
  static final int MAX_ATTEMPTS = 15;
  static final int DEFAULT_BATCH_SIZE = 100;
  private static final Set<Endpoint.PLATFORM_TYPE> IMPLANT_PLATFORMS =
      Set.of(
          Endpoint.PLATFORM_TYPE.Windows,
          Endpoint.PLATFORM_TYPE.Linux,
          Endpoint.PLATFORM_TYPE.MacOS);

  // Failures before the request reaches the EDR API.
  private static final Map<Class<? extends Exception>, String> UNREACHABLE =
      Map.of(
          ConnectException.class, "connection refused",
          ConnectTimeoutException.class, "connection timed out",
          NoRouteToHostException.class, "no route to host",
          UnknownHostException.class, "unknown host",
          SSLHandshakeException.class, "TLS handshake failed");

  private ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

  // Per device, the deliveries waiting for the one in flight. A device with an entry is busy.
  // Only touched from the single scheduler thread.
  private final Map<String, Deque<Delivery<A>>> deviceQueues = new HashMap<>();

  /** The action that sends an inject's implant to one agent. */
  public record AgentAction<A>(Agent agent, A action) {}

  /** The agent of an inject that a failed send is reported on. */
  private record Target(String tenantId, String injectId, String agentId) {}

  // No target for an action tied to no inject, such as the implant cleanup.
  private record Delivery<A>(A action, Optional<Target> target, Instant deadline) {}

  // -- HOOKS --

  /** Throws when the license does not allow this executor. */
  protected abstract void checkLicense(InjectStatus injectStatus);

  /** The action that sends the implant of this inject to one agent. */
  protected abstract A newAction(Inject inject, Injector injector, Agent agent, String token);

  /** The EDR's id of the action when the device must end it before taking the next one. */
  protected abstract Optional<String> send(A action);

  /** Throws {@link ExecutorRefusedException} when the action ended without running the payload. */
  protected boolean isFinished(String edrActionId) {
    return true;
  }

  protected abstract String agentReference(A action);

  protected abstract ExecutorService executorService();

  /**
   * The configured number of actions per batch. {@code null} or a value under 1 falls back to
   * {@link #defaultBatchSize()}: an absent connector config key is deserialized as {@code null} and
   * overrides the field default.
   */
  protected abstract Integer batchSize();

  protected int defaultBatchSize() {
    return DEFAULT_BATCH_SIZE;
  }

  protected Duration batchInterval() {
    return DEFAULT_BATCH_INTERVAL;
  }

  protected Duration retryDelay() {
    return RETRY_DELAY;
  }

  final int effectiveBatchSize() {
    Integer configured = batchSize();
    return configured != null && configured > 0 ? configured : defaultBatchSize();
  }

  // -- LAUNCH --

  // Every agent is launched with the batch.
  @Override
  public final void launchExecutorSubprocess(
      Inject inject, Endpoint assetEndpoint, Agent agent, String token) {}

  @Override
  public final List<Agent> launchBatchExecutorSubprocess(
      Inject inject, Set<Agent> agents, InjectStatus injectStatus, String token) {
    checkLicense(injectStatus);
    List<Agent> targets = new ArrayList<>(agents);
    // Sometimes assets from agents aren't fetched even with the EAGER property from Hibernate
    targets.forEach(agent -> agent.setAsset((Asset) Hibernate.unproxy(agent.getAsset())));
    targets = executorService().manageWithoutPlatformAgents(targets, injectStatus);
    Injector injector = injectorOf(inject);
    List<AgentAction<A>> actions = new ArrayList<>();
    for (Agent agent : targets) {
      if (IMPLANT_PLATFORMS.contains(((Endpoint) agent.getAsset()).getPlatform())) {
        actions.add(new AgentAction<>(agent, newAction(inject, injector, agent, token)));
      }
    }
    dispatch(inject, actions);
    return targets;
  }

  // -- DISPATCH --

  /** Sends actions tied to no inject, such as the implant cleanup: a failure is only logged. */
  protected final void dispatch(List<A> actions) {
    Instant deadline = executorService().getSendDeadline();
    sendInBatches(
        actions.stream()
            .map(action -> new Delivery<>(action, Optional.<Target>empty(), deadline))
            .toList());
  }

  /** Sends the implant of this inject: a failure ends the agent's execution in error. */
  protected final void dispatch(Inject inject, List<AgentAction<A>> actions) {
    String tenantId = inject.getTenant().getId();
    Instant deadline = executorService().getSendDeadline();
    List<Delivery<A>> deliveries = new ArrayList<>();
    for (AgentAction<A> agentAction : actions) {
      Target target = new Target(tenantId, inject.getId(), agentAction.agent().getId());
      deliveries.add(new Delivery<>(agentAction.action(), Optional.of(target), deadline));
    }
    sendInBatches(deliveries);
  }

  // Inside the launch transaction, sends once it commits: the inject is PENDING by then.
  private void sendInBatches(List<Delivery<A>> deliveries) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      scheduleBatches(deliveries);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            scheduleBatches(deliveries);
          }
        });
  }

  private void scheduleBatches(List<Delivery<A>> deliveries) {
    int size = effectiveBatchSize();
    for (int from = 0; from < deliveries.size(); from += size) {
      List<Delivery<A>> batch = deliveries.subList(from, Math.min(from + size, deliveries.size()));
      schedule(() -> sendBatch(batch), batchInterval().multipliedBy(from / size));
    }
  }

  // When the EDR API itself cannot be reached, the rest of the batch fails the same way at once.
  private void sendBatch(List<Delivery<A>> batch) {
    for (int i = 0; i < batch.size(); i++) {
      Optional<String> unreachable = sendOrQueue(batch.get(i));
      if (unreachable.isPresent()) {
        List<Delivery<A>> rest = batch.subList(i + 1, batch.size());
        log.error("Not sending to {} more agents: {}", rest.size(), unreachable.get());
        rest.forEach(delivery -> reportOn(delivery, unreachable.get()));
        return;
      }
    }
  }

  private Optional<String> sendOrQueue(Delivery<A> delivery) {
    String device = agentReference(delivery.action());
    Deque<Delivery<A>> queue = deviceQueues.get(device);
    if (queue != null) {
      queue.addLast(delivery);
      log.info("Agent {} busy with a previous action, {} waiting", device, queue.size());
      return Optional.empty();
    }
    deviceQueues.put(device, new ArrayDeque<>());
    return trySend(delivery);
  }

  // The reason the payload was not sent when the EDR API cannot be reached.
  private Optional<String> trySend(Delivery<A> delivery) {
    A action = delivery.action();
    if (isExpired(delivery)) {
      log.error("Gave up on agent {}: still busy", agentReference(action));
      reportOn(
          delivery,
          "The device or the EDR API stayed busy until the inject execution threshold,"
              + " the payload was not sent");
      next(delivery);
      return Optional.empty();
    }
    try {
      send(action)
          .ifPresentOrElse(edrActionId -> awaitEnd(delivery, edrActionId), () -> next(delivery));
    } catch (ExecutorBusyException e) {
      log.warn(
          "{} on agent {}, retry in {}s",
          e.getMessage(),
          agentReference(action),
          retryDelay().toSeconds());
      schedule(() -> trySend(delivery), retryDelay());
    } catch (RuntimeException e) {
      log.error("Sending to agent {} failed: {}", agentReference(action), e.getMessage(), e);
      whyNothingWasSent(e).ifPresent(reason -> reportOn(delivery, reason));
      next(delivery);
      return whyUnreachable(e).map(NOT_SENT::concat);
    }
    return Optional.empty();
  }

  private void awaitEnd(Delivery<A> delivery, String edrActionId) {
    schedule(
        () -> {
          if (hasEnded(delivery, edrActionId)) {
            next(delivery);
          } else {
            awaitEnd(delivery, edrActionId);
          }
        },
        retryDelay());
  }

  // Past the deadline, the implant's own report or the inject timeout decides.
  private boolean hasEnded(Delivery<A> delivery, String edrActionId) {
    String device = agentReference(delivery.action());
    try {
      if (isFinished(edrActionId)) {
        return true;
      }
    } catch (ExecutorRefusedException e) {
      log.error("EDR action {} on agent {} failed: {}", edrActionId, device, e.getMessage());
      reportOn(delivery, e.getReason());
      return true;
    } catch (RuntimeException e) {
      log.warn("Could not read EDR action {} on agent {}: {}", edrActionId, device, e.getMessage());
    }
    if (isExpired(delivery)) {
      log.warn("EDR action {} on agent {} still running at the deadline", edrActionId, device);
      return true;
    }
    return false;
  }

  private void next(Delivery<A> done) {
    String device = agentReference(done.action());
    Delivery<A> next = deviceQueues.get(device).pollFirst();
    if (next == null) {
      deviceQueues.remove(device);
    } else {
      schedule(() -> trySend(next), Duration.ZERO);
    }
  }

  private static boolean isExpired(Delivery<?> delivery) {
    return !Instant.now().isBefore(delivery.deadline());
  }

  // -- REPORT --

  private void reportOn(Delivery<A> delivery, String reason) {
    delivery.target().ifPresent(target -> report(target, reason, 1));
  }

  // A database or queue failure may pass: try again later.
  private void report(Target target, String reason, int attempt) {
    try {
      executorService()
          .reportSendFailure(target.tenantId(), target.injectId(), target.agentId(), reason);
    } catch (RuntimeException e) {
      if (isTransient(e) && attempt < MAX_ATTEMPTS) {
        log.warn(
            "Could not report the send failure of agent {}, retry {}/{} in {}s: {}",
            target.agentId(),
            attempt,
            MAX_ATTEMPTS - 1,
            retryDelay().toSeconds(),
            e.getMessage());
        schedule(() -> report(target, reason, attempt + 1), retryDelay());
        return;
      }
      log.error(
          "Could not report the send failure on inject {} for agent {}",
          target.injectId(),
          target.agentId(),
          e);
    }
  }

  // The database or the queue failed for a moment.
  private static boolean isTransient(RuntimeException e) {
    return e instanceof DataAccessException || e instanceof UncheckedIOException;
  }

  // -- FAILURE CHECKS --

  // Any other failure may come after the EDR got the request: the implant's report decides.
  private static Optional<String> whyNothingWasSent(Throwable failure) {
    return whyUnreachable(failure).or(() -> whyRefused(failure)).map(NOT_SENT::concat);
  }

  private static Optional<String> whyRefused(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ExecutorRefusedException refused) {
        return Optional.of(refused.getReason());
      }
    }
    return Optional.empty();
  }

  private static Optional<String> whyUnreachable(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      for (Map.Entry<Class<? extends Exception>, String> unreachable : UNREACHABLE.entrySet()) {
        if (unreachable.getKey().isInstance(cause)) {
          return Optional.of("the EDR API cannot be reached (" + unreachable.getValue() + ")");
        }
      }
    }
    return Optional.empty();
  }

  // -- SCHEDULER --

  private void schedule(Runnable task, Duration delay) {
    scheduler.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
  }

  @Override
  public void shutdown() {
    scheduler.shutdown();
  }

  @VisibleForTesting
  public void setScheduler(ScheduledExecutorService scheduler) {
    this.scheduler = scheduler;
  }
}

package io.openaev.executors;

import static io.openaev.executors.utils.EdrHttpUtils.apiDownMessage;
import static io.openaev.executors.utils.EdrHttpUtils.errorTraceMessage;

import io.openaev.executors.ErrorTraceWriter.InjectAgent;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The tasks waiting to be sent to one EDR: in batches, one at a time per device. A busy device is
 * tried again until the time limit. When the device must finish an action, the next one waits for
 * it.
 */
@Slf4j
class ActionQueue<A> {

  /** An action, the agent to put in error if it fails (none for the cleanup), its time limit. */
  record Task<A>(A action, Optional<InjectAgent> injectAgent, Instant deadline) {}

  private static final String TOO_LATE =
      "The payload could not be sent before the inject execution threshold";
  private static final String STOPPED = "The executor stopped before the payload was sent";
  private static final String NOT_STARTED =
      " did not start the action before the inject execution threshold, OpenAEV asked to cancel it";
  private static final String NOT_RUN = " ended the action without running the payload";
  private static final String WAITING =
      "Waiting: the device is busy, the payload is sent once it is free";
  private static final String SATURATED = " (the device is saturated, %d payloads waiting for it)";

  private final BatchExecutorContextService<A> edr;
  private final ErrorTraceWriter errorTraces;
  private final StaleActionCleaner<A> staleActions;
  private ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

  // For each busy device, the tasks waiting their turn. Only used from the scheduler thread.
  private final Map<String, Deque<Task<A>>> waitLists = new HashMap<>();

  // Why the EDR last refused each task, shown when it gives up. Only used from the scheduler
  // thread.
  private final Map<Task<A>, ExecutorBusyException> busyReasons = new IdentityHashMap<>();

  // When each task was first refused as busy, and the tasks already traced as waiting. Only used
  // from the scheduler thread.
  private final Map<Task<A>, Instant> busySince = new IdentityHashMap<>();
  private final Set<Task<A>> warnedBusy = Collections.newSetFromMap(new IdentityHashMap<>());

  // The tasks not sent yet: they end in error when the executor stops.
  private final Set<Task<A>> notSent =
      Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

  ActionQueue(BatchExecutorContextService<A> edr) {
    this.edr = edr;
    this.errorTraces = new ErrorTraceWriter(edr, this);
    this.staleActions = new StaleActionCleaner<>(edr);
  }

  // -- BATCHES --

  // During a launch, waits until the inject is saved: an error can then be shown on it.
  void add(List<Task<A>> tasks) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      scheduleBatches(tasks);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            scheduleBatches(tasks);
          }
        });
  }

  private void scheduleBatches(List<Task<A>> tasks) {
    if (scheduler.isShutdown()) {
      tasks.forEach(task -> writeErrorTrace(task, STOPPED));
      return;
    }
    notSent.addAll(tasks);
    int size = edr.effectiveBatchSize();
    for (int from = 0; from < tasks.size(); from += size) {
      List<Task<A>> batch = tasks.subList(from, Math.min(from + size, tasks.size()));
      schedule(() -> sendBatch(batch), edr.batchInterval().multipliedBy(from / size));
    }
  }

  // When the EDR API cannot be reached, the rest of the batch fails at once.
  private void sendBatch(List<Task<A>> batch) {
    for (int i = 0; i < batch.size(); i++) {
      Optional<String> apiDown = sendOrWait(batch.get(i));
      if (apiDown.isPresent()) {
        List<Task<A>> rest = batch.subList(i + 1, batch.size());
        log.error("Not sending to {} more agents: {}", rest.size(), apiDown.get());
        rest.stream().filter(notSent::remove).forEach(task -> writeErrorTrace(task, apiDown.get()));
        return;
      }
    }
  }

  // -- ONE DEVICE --

  // Sends now when the device is free, else waits behind the task in progress.
  private Optional<String> sendOrWait(Task<A> task) {
    String deviceId = edr.deviceId(task.action());
    Deque<Task<A>> waitList = waitLists.get(deviceId);
    if (waitList != null) {
      waitList.addLast(task);
      busySince.putIfAbsent(task, Instant.now());
      log.info("Device {} busy with a previous action, {} waiting", deviceId, waitList.size());
      return Optional.empty();
    }
    waitLists.put(deviceId, new ArrayDeque<>());
    return trySend(task);
  }

  // Returns why nothing was sent when the EDR API cannot be reached.
  private Optional<String> trySend(Task<A> task) {
    // A stop already ended it in error: it must not leave.
    if (!notSent.remove(task)) {
      return Optional.empty();
    }
    A action = task.action();
    ExecutorBusyException busy = busyReasons.remove(task);
    if (isTooLate(task)) {
      log.error("Gave up on device {}: its time limit is reached", edr.deviceId(action));
      String message = busy == null ? TOO_LATE : TOO_LATE + withReason(busy);
      writeErrorTrace(task, message);
      if (busy != null && busy.isSessionOpen()) {
        endLateQueued(edr.deviceId(action), message);
      }
      sendNext(task);
      return Optional.empty();
    }
    staleActions.clean(edr.deviceId(action));
    try {
      edr.send(action)
          .ifPresentOrElse(actionId -> waitUntilDone(task, actionId), () -> sendNext(task));
    } catch (ExecutorBusyException e) {
      notSent.add(task);
      busyReasons.put(task, e);
      traceWaitingOnce(task, e);
      log.warn(
          "{} on device {}, retry in {}s",
          e.getMessage(),
          edr.deviceId(action),
          edr.retryDelay().toSeconds());
      schedule(() -> trySend(task), edr.retryDelay());
    } catch (RuntimeException e) {
      log.error("Sending to device {} failed: {}", edr.deviceId(action), e.getMessage(), e);
      errorTraceMessage(e).ifPresent(message -> writeErrorTrace(task, message));
      sendNext(task);
      return apiDownMessage(e);
    }
    return Optional.empty();
  }

  // -- BUSY DEVICE --

  private void traceWaitingOnce(Task<A> task, ExecutorBusyException busy) {
    busySince.putIfAbsent(task, Instant.now());
    traceWaiting(task, withReason(busy));
    traceQueuedWaiting(edr.deviceId(task.action()), withReason(busy));
  }

  private void traceQueuedWaiting(String deviceId, String reason) {
    waitLists
        .getOrDefault(deviceId, new ArrayDeque<>())
        .forEach(queued -> traceWaiting(queued, reason));
  }

  // A task queued behind a running action never reaches trySend: it is checked on each poll.
  private void checkQueued(String deviceId) {
    traceQueuedWaiting(deviceId, "");
    Deque<Task<A>> waitList = waitLists.get(deviceId);
    if (waitList != null) {
      endLateQueued(deviceId, TOO_LATE + SATURATED.formatted(waitList.size()));
    }
  }

  private void traceWaiting(Task<A> task, String reason) {
    Instant since = busySince.get(task);
    boolean waitedLongEnough =
        since != null && Duration.between(since, Instant.now()).compareTo(edr.busyWarning()) >= 0;
    if (waitedLongEnough && warnedBusy.add(task)) {
      writeWaitingTrace(task, WAITING + reason);
    }
  }

  // Only past their own threshold, so the threshold message stays true.
  private void endLateQueued(String deviceId, String message) {
    Deque<Task<A>> waitList = waitLists.get(deviceId);
    if (waitList == null) {
      return;
    }
    Iterator<Task<A>> waiting = waitList.iterator();
    while (waiting.hasNext()) {
      Task<A> next = waiting.next();
      if (next.injectAgent().isPresent() && isTooLate(next) && notSent.remove(next)) {
        waiting.remove();
        forgetBusy(next);
        writeErrorTrace(next, message);
      }
    }
  }

  private String withReason(ExecutorBusyException busy) {
    return " (" + edr.executorName() + ": " + busy.getReason() + ")";
  }

  private void forgetBusy(Task<A> task) {
    busySince.remove(task);
    warnedBusy.remove(task);
  }

  private void waitUntilDone(Task<A> task, String actionId) {
    schedule(
        () -> {
          checkQueued(edr.deviceId(task.action()));
          if (isDone(task, actionId)) {
            sendNext(task);
          } else {
            waitUntilDone(task, actionId);
          }
        },
        edr.retryDelay());
  }

  // After the time limit, we stop waiting: the implant report or the inject timeout decides.
  private boolean isDone(Task<A> task, String actionId) {
    String deviceId = edr.deviceId(task.action());
    BatchExecutorContextService.ActionStatus status = null;
    try {
      status = edr.actionStatus(actionId);
      boolean ended =
          switch (status.state()) {
            case ENDED -> true;
            case NOT_RUN -> {
              log.error(
                  "EDR action {} on device {} ended {} without the payload",
                  actionId,
                  deviceId,
                  status.edrStatus());
              writeErrorTrace(task, edr.executorName() + NOT_RUN + " (" + status.edrStatus() + ")");
              yield true;
            }
            case RUNNING, PENDING -> false;
          };
      if (ended) {
        return true;
      }
    } catch (ExecutorRefusedException e) {
      log.warn("Cannot follow EDR action {} on device {}: {}", actionId, deviceId, e.getMessage());
      return true;
    } catch (RuntimeException e) {
      log.warn("Could not read EDR action {} on device {}: {}", actionId, deviceId, e.getMessage());
    }
    if (isTooLate(task)) {
      // A cleanup is never cancelled: it would leave payloads on the device.
      if (task.injectAgent().isPresent()
          && status != null
          && status.state() == ActionState.PENDING) {
        log.warn("EDR action {} on device {} not started at the deadline", actionId, deviceId);
        writeErrorTrace(task, edr.executorName() + NOT_STARTED);
        cancel(actionId, deviceId, true);
      } else {
        log.warn("EDR action {} on device {} still running at the deadline", actionId, deviceId);
      }
      return true;
    }
    return false;
  }

  // A cancel that fails must not keep the next task waiting; a busy EDR gets one more try.
  private void cancel(String actionId, String deviceId, boolean retry) {
    try {
      edr.cancel(actionId);
    } catch (ExecutorBusyException e) {
      if (retry) {
        log.warn("EDR busy, retrying the cancel of action {} on device {}", actionId, deviceId);
        schedule(() -> cancel(actionId, deviceId, false), edr.retryDelay());
      } else {
        log.warn(
            "Could not cancel EDR action {} on device {}: {}", actionId, deviceId, e.getMessage());
      }
    } catch (ExecutorRefusedException e) {
      log.info("EDR action {} on device {} is no longer cancellable", actionId, deviceId);
    } catch (RuntimeException e) {
      log.warn(
          "Could not cancel EDR action {} on device {}: {}", actionId, deviceId, e.getMessage());
    }
  }

  // Sends the next task of the device, or frees the device when none is waiting.
  private void sendNext(Task<A> done) {
    forgetBusy(done);
    String deviceId = edr.deviceId(done.action());
    Task<A> next = waitLists.get(deviceId).pollFirst();
    if (next == null) {
      waitLists.remove(deviceId);
    } else {
      schedule(() -> trySend(next), Duration.ZERO);
    }
  }

  private static boolean isTooLate(Task<?> task) {
    return !Instant.now().isBefore(task.deadline());
  }

  private void writeErrorTrace(Task<A> task, String message) {
    task.injectAgent().ifPresent(injectAgent -> errorTraces.write(injectAgent, message));
  }

  private void writeWaitingTrace(Task<A> task, String message) {
    task.injectAgent().ifPresent(injectAgent -> errorTraces.writeWaiting(injectAgent, message));
  }

  // -- SCHEDULER --

  void schedule(Runnable work, Duration delay) {
    try {
      scheduler.schedule(work, delay.toMillis(), TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException e) {
      log.warn("{} executor stopped: a planned send step is dropped", edr.executorName());
    }
  }

  // Stops at once: what is not sent yet ends in error instead of waiting for the inject timeout.
  void shutdown() {
    scheduler.shutdownNow();
    List<Task<A>> stopped;
    synchronized (notSent) {
      stopped = new ArrayList<>(notSent);
      notSent.clear();
    }
    stopped.forEach(task -> writeErrorTrace(task, STOPPED));
  }

  void setScheduler(ScheduledExecutorService scheduler) {
    this.scheduler = scheduler;
  }
}

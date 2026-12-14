package io.openaev.executors;

import static io.openaev.executors.utils.EdrHttpUtils.apiDownMessage;
import static io.openaev.executors.utils.EdrHttpUtils.errorTraceMessage;

import io.openaev.executors.BatchExecutorContextService.ActionState;
import io.openaev.executors.BatchExecutorContextService.OpenAction;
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

  private final BatchExecutorContextService<A> edr;
  private final ErrorTraceWriter errorTraces;
  private ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

  // For each busy device, the tasks waiting their turn. Only used from the scheduler thread.
  private final Map<String, Deque<Task<A>>> waitLists = new HashMap<>();

  // Why the EDR last refused each task, shown when it gives up. Only used from the scheduler
  // thread.
  private final Map<Task<A>, String> busyReasons = new IdentityHashMap<>();

  // The tasks not sent yet: they end in error when the executor stops.
  private final Set<Task<A>> notSent =
      Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

  ActionQueue(BatchExecutorContextService<A> edr) {
    this.edr = edr;
    this.errorTraces = new ErrorTraceWriter(edr, this);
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
    String busyReason = busyReasons.remove(task);
    if (isTooLate(task)) {
      log.error("Gave up on device {}: its time limit is reached", edr.deviceId(action));
      writeErrorTrace(
          task,
          busyReason == null
              ? TOO_LATE
              : TOO_LATE + " (" + edr.executorName() + ": " + busyReason + ")");
      sendNext(task);
      return Optional.empty();
    }
    cancelStaleActions(edr.deviceId(action));
    try {
      edr.send(action)
          .ifPresentOrElse(actionId -> waitUntilDone(task, actionId), () -> sendNext(task));
    } catch (ExecutorBusyException e) {
      notSent.add(task);
      if (e.getReason() != null) {
        busyReasons.put(task, e.getReason());
      }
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

  // The queue lives in memory: a restart, or an action the EDR never ended, leaves an action open
  // that blocks the device. A failure here never stops the send.
  private void cancelStaleActions(String deviceId) {
    List<OpenAction> openActions;
    try {
      openActions = edr.openActions(deviceId);
    } catch (RuntimeException e) {
      log.warn("Could not read the open actions of device {}: {}", deviceId, e.getMessage());
      return;
    }
    Instant staleBefore = Instant.now().minus(edr.staleActionAge());
    for (OpenAction openAction : openActions) {
      if (isStale(openAction, staleBefore)) {
        try {
          edr.cancelStale(openAction.id());
          log.info("Cancelled stale EDR action {} on device {}", openAction.id(), deviceId);
        } catch (RuntimeException e) {
          log.warn(
              "Could not cancel stale EDR action {} on device {}: {}",
              openAction.id(),
              deviceId,
              e.getMessage());
        }
      }
    }
  }

  // A pending action never ran, whoever started it; a running one is only cut when OpenAEV started
  // it, never the session of an analyst.
  private static boolean isStale(OpenAction openAction, Instant staleBefore) {
    if (openAction.createdAt() == null || !openAction.createdAt().isBefore(staleBefore)) {
      return false;
    }
    return openAction.state() == ActionState.PENDING
        || (openAction.state() == ActionState.RUNNING && openAction.startedByOpenAev());
  }

  private void waitUntilDone(Task<A> task, String actionId) {
    schedule(
        () -> {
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
          && status.state() == BatchExecutorContextService.ActionState.PENDING) {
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

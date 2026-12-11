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
  private static final String STILL_RUNNING =
      " was still running at the inject execution threshold, OpenAEV asked to cancel it";
  private static final String NOT_RUN = " ended the action without running the payload";
  private static final String BUSY_GIVE_UP =
      "The payload could not be sent: the device stayed busy with another session for ";

  // When each task was first refused as busy, and the tasks already traced as waiting.
  // Only used from the scheduler thread.
  private final Map<Task<A>, Instant> busySince = new IdentityHashMap<>();
  private final Set<Task<A>> warnedBusy = Collections.newSetFromMap(new IdentityHashMap<>());
  // When OpenAEV cancelled the session that kept the device of a task busy.
  private final Map<Task<A>, Instant> cancelledBusy = new IdentityHashMap<>();

  private final BatchExecutorContextService<A> edr;
  private final ErrorTraceWriter errorTraces;
  private ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

  // For each busy device, the tasks waiting their turn. Only used from the scheduler thread.
  private final Map<String, Deque<Task<A>>> waitLists = new HashMap<>();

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
    if (isTooLate(task)) {
      log.error("Gave up on device {}: its time limit is reached", edr.deviceId(action));
      writeErrorTrace(task, TOO_LATE);
      sendNext(task);
      return Optional.empty();
    }
    try {
      edr.send(action)
          .ifPresentOrElse(actionId -> waitUntilDone(task, actionId), () -> sendNext(task));
    } catch (ExecutorBusyException e) {
      onBusy(task, e);
      return Optional.empty();
    } catch (RuntimeException e) {
      forgetBusy(task);
      log.error("Sending to device {} failed: {}", edr.deviceId(action), e.getMessage(), e);
      errorTraceMessage(e).ifPresent(message -> writeErrorTrace(task, message));
      sendNext(task);
      return apiDownMessage(e);
    }
    return Optional.empty();
  }

  // -- BUSY DEVICE --

  // Tried again; the inject says once why it waits, and the wait is bounded by the EDR's limit.
  private void onBusy(Task<A> task, ExecutorBusyException e) {
    String deviceId = edr.deviceId(task.action());
    Instant now = Instant.now();
    Instant since = busySince.computeIfAbsent(task, t -> now);
    Duration busyFor = Duration.between(since, now);
    Optional<Duration> limit = edr.busyLimit();
    // After a cancel, the device gets one more limit to free itself.
    Instant limitFrom = cancelledBusy.getOrDefault(task, since);
    boolean overLimit =
        limit.isPresent() && Duration.between(limitFrom, now).compareTo(limit.get()) >= 0;
    boolean warn = !warnedBusy.contains(task) && busyFor.compareTo(edr.busyWarning()) >= 0;
    Optional<BatchExecutorContextService.BusyAction> busyAction =
        warn || overLimit ? readBusyAction(task) : Optional.empty();
    if (warn) {
      warnedBusy.add(task);
      writeWaitingTrace(task, waitingMessage(since, busyAction));
    }
    if (overLimit && !giveUpOrCancel(task, since, busyAction)) {
      return;
    }
    notSent.add(task);
    log.warn(
        "{} on device {}, busy for {}s, retry in {}s",
        e.getMessage(),
        deviceId,
        busyFor.toSeconds(),
        edr.retryDelay().toSeconds());
    schedule(() -> trySend(task), edr.retryDelay());
  }

  // Over the limit: cancels a session OpenAEV requested once and tries again, else gives up the
  // device. Returns true when the task is tried again.
  private boolean giveUpOrCancel(
      Task<A> task, Instant since, Optional<BatchExecutorContextService.BusyAction> busyAction) {
    String deviceId = edr.deviceId(task.action());
    if (busyAction.isPresent()
        && busyAction.get().openAev()
        && cancelledBusy.putIfAbsent(task, Instant.now()) == null) {
      String actionId = busyAction.get().id();
      log.warn(
          "Device {} busy since {} with EDR action {} ({}): cancelling it",
          deviceId,
          since,
          actionId,
          busyAction.get().edrStatus());
      try {
        edr.cancelBusyAction(actionId);
      } catch (RuntimeException e) {
        log.warn(
            "Could not cancel EDR action {} on device {}: {}", actionId, deviceId, e.getMessage());
      }
      return true;
    }
    String message =
        BUSY_GIVE_UP
            + Duration.between(since, Instant.now()).toMinutes()
            + " minutes"
            + busyAction.map(ActionQueue::describe).orElse("");
    log.error("Gave up on device {}: {}", deviceId, message);
    giveUpDevice(task, message);
    return false;
  }

  // The device stays held: the tasks waiting behind this one would wait as long, so they end now.
  private void giveUpDevice(Task<A> task, String message) {
    forgetBusy(task);
    writeErrorTrace(task, message);
    Deque<Task<A>> waitList = waitLists.remove(edr.deviceId(task.action()));
    if (waitList != null) {
      waitList.stream().filter(notSent::remove).forEach(next -> writeErrorTrace(next, message));
    }
  }

  private Optional<BatchExecutorContextService.BusyAction> readBusyAction(Task<A> task) {
    try {
      return edr.busyAction(task.action());
    } catch (RuntimeException e) {
      log.warn(
          "Could not read what keeps device {} busy: {}",
          edr.deviceId(task.action()),
          e.getMessage());
      return Optional.empty();
    }
  }

  private String waitingMessage(
      Instant since, Optional<BatchExecutorContextService.BusyAction> busyAction) {
    return "Waiting: the device is busy with another "
        + edr.executorName()
        + " session since "
        + since
        + busyAction.map(ActionQueue::describe).orElse("")
        + ". The payload is sent once the device is free.";
  }

  private static String describe(BatchExecutorContextService.BusyAction action) {
    return " (active action "
        + action.id()
        + ", "
        + action.edrStatus()
        + (action.since() != null ? " since " + action.since() : "")
        + (action.openAev() ? ", requested by OpenAEV" : ", not requested by OpenAEV")
        + ")";
  }

  private void forgetBusy(Task<A> task) {
    busySince.remove(task);
    warnedBusy.remove(task);
    cancelledBusy.remove(task);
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

  // After the time limit, we stop waiting and cancel the action: it must not block the device.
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
      if (task.injectAgent().isPresent()) {
        boolean pending =
            status != null && status.state() == BatchExecutorContextService.ActionState.PENDING;
        log.warn("EDR action {} on device {} not finished at the deadline", actionId, deviceId);
        writeErrorTrace(task, edr.executorName() + (pending ? NOT_STARTED : STILL_RUNNING));
        cancel(actionId, deviceId, true);
      } else {
        log.warn("EDR cleanup {} on device {} still running at the deadline", actionId, deviceId);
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

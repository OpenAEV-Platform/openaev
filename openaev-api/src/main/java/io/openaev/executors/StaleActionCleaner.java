package io.openaev.executors;

import io.openaev.executors.BatchExecutorContextService.OpenAction;
import java.time.Instant;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * Cancels the actions an earlier send left open on a device. The queue lives in memory: a restart,
 * or an action the EDR never ended, leaves an action open that blocks the device.
 */
@Slf4j
class StaleActionCleaner<A> {

  private final BatchExecutorContextService<A> edr;

  StaleActionCleaner(BatchExecutorContextService<A> edr) {
    this.edr = edr;
  }

  /** Best effort: a failure here never stops the send. */
  void clean(String deviceId) {
    List<OpenAction> openActions;
    try {
      openActions = edr.openActions(deviceId);
    } catch (RuntimeException e) {
      log.warn("Could not read the open actions of device {}: {}", deviceId, e.getMessage());
      return;
    }
    Instant staleBefore = Instant.now().minus(edr.staleActionAge());
    openActions.stream()
        .filter(openAction -> openAction.isStale(staleBefore))
        .forEach(openAction -> cancel(openAction, deviceId));
  }

  private void cancel(OpenAction openAction, String deviceId) {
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

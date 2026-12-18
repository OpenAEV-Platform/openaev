package io.openaev.executors;

import java.time.Instant;

/** An action the EDR still holds on a device, and whether OpenAEV started it. */
public record OpenAction(
    String id, ActionState state, Instant createdAt, boolean startedByOpenAev) {

  /**
   * Opened before {@code staleBefore} and safe to cut: a pending action never ran, whoever started
   * it; a running one only when OpenAEV started it, never the session of an analyst.
   */
  boolean isStale(Instant staleBefore) {
    if (createdAt == null || !createdAt.isBefore(staleBefore)) {
      return false;
    }
    return state == ActionState.PENDING || (state == ActionState.RUNNING && startedByOpenAev);
  }
}

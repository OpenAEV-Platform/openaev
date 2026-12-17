package io.openaev.executors.exception;

import lombok.Getter;

/** The device or the EDR API is busy for now: the send is tried again later. */
@Getter
public class ExecutorBusyException extends ExecutorException {

  private static final String RATE_LIMITED = "rate limited (HTTP 429)";
  private static final String SESSION_OPEN = "another session is open on the device";

  // Shown on the inject when the device stays busy: a fixed text, never the EDR response.
  private final String reason;

  private ExecutorBusyException(String reason, String executorName) {
    super(reason, executorName);
    this.reason = reason;
  }

  public static ExecutorBusyException rateLimited(String executorName) {
    return new ExecutorBusyException(RATE_LIMITED, executorName);
  }

  /** The EDR runs one session at a time on the device, and another one is open. */
  public static ExecutorBusyException sessionOpen(String executorName) {
    return new ExecutorBusyException(SESSION_OPEN, executorName);
  }

  /** True when another session holds the device, not when the EDR API limits the calls. */
  public boolean isSessionOpen() {
    return SESSION_OPEN.equals(reason);
  }
}

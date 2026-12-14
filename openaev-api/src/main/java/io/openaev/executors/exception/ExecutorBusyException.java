package io.openaev.executors.exception;

import lombok.Getter;

/** The device or the EDR API is busy for now: the send is tried again later. */
@Getter
public class ExecutorBusyException extends ExecutorException {

  // Shown on the inject when the device stays busy. Never the EDR response.
  private final String reason;

  public ExecutorBusyException(String message, String executorName) {
    this(message, null, executorName);
  }

  public ExecutorBusyException(String message, String reason, String executorName) {
    super(message, executorName);
    this.reason = reason;
  }

  public static ExecutorBusyException rateLimited(String executorName) {
    return new ExecutorBusyException(
        "rate limited (HTTP 429)", "rate limited (HTTP 429)", executorName);
  }
}

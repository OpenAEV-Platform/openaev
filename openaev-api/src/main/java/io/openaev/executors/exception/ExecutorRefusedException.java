package io.openaev.executors.exception;

import lombok.Getter;

/** The EDR turned the call down, or the call stopped before the payload left: nothing runs. */
@Getter
public class ExecutorRefusedException extends ExecutorException {

  // Shown on the inject: never the EDR response, which can echo the command and its token.
  private final String reason;

  public ExecutorRefusedException(String reason, String detail, String executorName) {
    super(reason + ": " + detail, executorName);
    this.reason = executorName + " " + reason;
  }

  public ExecutorRefusedException(Throwable cause, String reason, String executorName) {
    super(cause, reason + ": " + cause.getMessage(), executorName);
    this.reason = executorName + " " + reason;
  }
}

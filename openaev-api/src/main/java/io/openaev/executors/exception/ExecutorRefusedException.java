package io.openaev.executors.exception;

import static io.openaev.executors.utils.EdrHttpUtils.loggable;

import lombok.Getter;

/** The EDR said no, or the call stopped before the payload left: nothing runs. */
@Getter
public class ExecutorRefusedException extends ExecutorException {

  // Shown on the inject. Never the EDR response: it can contain the command and its token.
  private final String reason;

  public ExecutorRefusedException(String reason, String detail, String executorName) {
    super(reason + ": " + loggable(detail), executorName);
    this.reason = executorName + " " + reason;
  }

  public ExecutorRefusedException(Throwable cause, String reason, String executorName) {
    super(cause, reason + ": " + loggable(cause.getMessage()), executorName);
    this.reason = executorName + " " + reason;
  }
}

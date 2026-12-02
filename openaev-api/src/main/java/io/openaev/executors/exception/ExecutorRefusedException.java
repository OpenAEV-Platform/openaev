package io.openaev.executors.exception;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_LOGGED_BODY_LIMIT;
import static org.apache.commons.lang3.StringUtils.abbreviate;

import lombok.Getter;

/** The EDR turned the call down, or the call stopped before the payload left: nothing runs. */
@Getter
public class ExecutorRefusedException extends ExecutorException {

  // Shown on the inject: never the EDR response, which can echo the command and its token.
  private final String reason;

  public ExecutorRefusedException(String reason, String detail, String executorName) {
    super(reason + ": " + abbreviate(detail, EDR_LOGGED_BODY_LIMIT), executorName);
    this.reason = executorName + " " + reason;
  }

  public ExecutorRefusedException(Throwable cause, String reason, String executorName) {
    super(
        cause, reason + ": " + abbreviate(cause.getMessage(), EDR_LOGGED_BODY_LIMIT), executorName);
    this.reason = executorName + " " + reason;
  }
}

package io.openaev.executors.exception;

/** The device or the EDR API is busy for now: the send is tried again later. */
public class ExecutorBusyException extends ExecutorException {

  public ExecutorBusyException(String message, String executorName) {
    super(message, executorName);
  }

  public static ExecutorBusyException rateLimited(String executorName) {
    return new ExecutorBusyException("rate limited (HTTP 429)", executorName);
  }
}

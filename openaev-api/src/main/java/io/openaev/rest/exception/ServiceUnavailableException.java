package io.openaev.rest.exception;

/**
 * The request met a passing failure: nothing was written and the same request can be sent again.
 */
public class ServiceUnavailableException extends RuntimeException {

  public ServiceUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}

package io.openaev.service.exception;

/** Raised when an account already holds the most live streams it may open. */
public class TooManyStreamsException extends RuntimeException {

  public static final int RETRY_AFTER_SECONDS = 30;

  // No stack trace: a refusal is an expected answer and is raised once per request.
  public TooManyStreamsException() {
    super("Too many streams are open for this account", null, false, false);
  }
}

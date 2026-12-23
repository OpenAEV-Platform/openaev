package io.openaev.exception;

/** Every notifier test slot is taken: the test is refused at once and can be sent later. */
public class NotifierTestCapacityReachedException extends RuntimeException {

  public NotifierTestCapacityReachedException() {
    super("Too many notifier tests are pending. Try again in a moment.");
  }
}

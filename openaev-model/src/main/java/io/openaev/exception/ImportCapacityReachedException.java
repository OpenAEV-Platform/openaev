package io.openaev.exception;

/** Every archive import slot is taken: the import is refused at once and can be sent later. */
public class ImportCapacityReachedException extends RuntimeException {

  public ImportCapacityReachedException(int maxConcurrentImports) {
    super(
        "Too many archive imports are running (at most "
            + maxConcurrentImports
            + " at once). Try again in a moment.");
  }
}

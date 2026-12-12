package io.openaev.exception;

/** An import archive passes one of the configured import limits; the message names the limit. */
public class ImportArchiveLimitException extends ActionRefusedException {

  public ImportArchiveLimitException(String message) {
    super(message);
  }
}

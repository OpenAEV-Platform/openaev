package io.openaev.exception;

/** An import archive passes an import limit or repeats an entry; the message says which. */
public class ImportArchiveLimitException extends ActionRefusedException {

  public ImportArchiveLimitException(String message) {
    super(message);
  }
}

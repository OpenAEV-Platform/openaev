package io.openaev.lab.provider;

/** A lab VM could not be created, driven or deleted: the lab run that needed it fails. */
public class LabProviderException extends RuntimeException {

  public LabProviderException(String message) {
    super(message);
  }

  public LabProviderException(String message, Throwable cause) {
    super(message, cause);
  }
}

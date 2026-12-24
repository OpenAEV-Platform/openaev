package io.openaev.exception;

/** An action refused on a protected (Danger Zone) entity: a bad request. */
public class ProtectedEntityException extends ActionRefusedException {

  public ProtectedEntityException(String message) {
    super(message);
  }
}

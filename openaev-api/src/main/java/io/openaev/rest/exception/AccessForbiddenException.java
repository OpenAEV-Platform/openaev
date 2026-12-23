package io.openaev.rest.exception;

/**
 * The caller holds the right a request needs in no tenant of the request scope. A right held in
 * some of them only is a {@link TenantScopeForbiddenException}.
 */
public class AccessForbiddenException extends RuntimeException {

  public AccessForbiddenException(String reason) {
    super(reason);
  }
}

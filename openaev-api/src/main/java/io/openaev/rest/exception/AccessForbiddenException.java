package io.openaev.rest.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The caller holds the right a request needs in no tenant of the request scope, for a decision a
 * service takes in its own code. A 403 {@link ResponseStatusException}, like the refusal of the
 * access control aspect, so that the audit log records both alike. A right held in some tenants of
 * the scope only is a {@link TenantScopeForbiddenException}.
 */
public class AccessForbiddenException extends ResponseStatusException {

  public AccessForbiddenException(String reason) {
    super(HttpStatus.FORBIDDEN, reason);
  }
}

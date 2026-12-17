package io.openaev.rest.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The caller holds the right a request needs in some tenants of the request scope but not in all of
 * them. The message names the rule and the remedy, never the tenant that refused, so the response
 * discloses no membership beyond what the caller sent.
 *
 * <p>A 403 {@link ResponseStatusException}, like the refusal in every tenant of the scope, so that
 * the audit log records it as an unauthorized access.
 */
public class TenantScopeForbiddenException extends ResponseStatusException {

  public static final String MESSAGE =
      "TENANT_SCOPE_FORBIDDEN: the right this request needs is missing in at least one tenant of"
          + " its scope. Select only tenants where it is held, with the X-Tenant-Ids header or the"
          + " /api/tenants/{tenantId}/ route.";

  public TenantScopeForbiddenException() {
    super(HttpStatus.FORBIDDEN, MESSAGE);
  }
}

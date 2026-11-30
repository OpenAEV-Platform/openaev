package io.openaev.rest.exception;

/**
 * A read that answers for one tenant, called by a caller that is a member of no tenant on a route
 * that names none: its scope holds no tenant, so there is nothing to read. The response carries the
 * code only, which the client translates.
 */
public class TenantMembershipRequiredException extends RuntimeException {

  public static final String CODE = "TENANT_MEMBERSHIP_REQUIRED";

  public TenantMembershipRequiredException() {
    super(CODE);
  }
}

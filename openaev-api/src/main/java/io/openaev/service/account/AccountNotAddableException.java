package io.openaev.service.account;

import io.openaev.rest.exception.ForbiddenException;

/**
 * The caller is not a platform administrator, and the existing account found by e-mail is not a
 * member of the tenant the request writes in, or is a platform administrator.
 *
 * <p>Its {@link #MESSAGE} is sent in the body by {@code RestBehavior}: the default error body drops
 * the message of a {@link ForbiddenException}.
 */
public class AccountNotAddableException extends ForbiddenException {

  public static final String MESSAGE =
      "This account can only be added to this tenant or changed by a platform administrator.";

  public AccountNotAddableException() {
    super(MESSAGE);
  }
}

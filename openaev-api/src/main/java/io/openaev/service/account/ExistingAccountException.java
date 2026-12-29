package io.openaev.service.account;

import io.openaev.rest.exception.ConflictException;

/**
 * The e-mail already has an account and the caller asked to be told instead of attaching it. The
 * reason is one of the codes below, which the users screen reads.
 */
public class ExistingAccountException extends ConflictException {

  public static final String ALREADY_MEMBER = "USER_ALREADY_MEMBER";
  public static final String TYPE_MISMATCH = "USER_TYPE_MISMATCH";
  public static final String EXISTS_OUTSIDE_TENANT = "USER_EXISTS_OUTSIDE_TENANT";

  public ExistingAccountException(String code) {
    super(code);
  }
}

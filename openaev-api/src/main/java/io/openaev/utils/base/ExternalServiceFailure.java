package io.openaev.utils.base;

import jakarta.mail.AuthenticationFailedException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

public enum ExternalServiceFailure {
  AUTHENTICATION_REFUSED("Authentication refused"),
  SERVER_UNREACHABLE("Server unreachable"),
  CONNECTION_FAILED("Connection failed");

  private final String reason;

  ExternalServiceFailure(String reason) {
    this.reason = reason;
  }

  public String reason() {
    return reason;
  }

  public static ExternalServiceFailure of(Exception failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof AuthenticationFailedException) {
        return AUTHENTICATION_REFUSED;
      }
      if (cause instanceof ConnectException
          || cause instanceof NoRouteToHostException
          || cause instanceof UnknownHostException
          || cause instanceof SocketTimeoutException) {
        return SERVER_UNREACHABLE;
      }
    }
    return CONNECTION_FAILED;
  }
}

package io.openaev.executors.utils;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.util.Timeout;

/** How every EDR client calls its API and reads its answers. */
public final class EdrHttpUtils {

  // A host that does not answer fails fast, so a down EDR API does not hold up the batch.
  public static final Timeout EDR_CONNECT_TIMEOUT = Timeout.ofSeconds(10);
  // A stuck send would hold up the sends to every other device of the batch.
  public static final Timeout EDR_SEND_TIMEOUT = Timeout.ofSeconds(60);
  // Device listings and hunting queries, which a large tenant answers slowly.
  public static final Timeout EDR_QUERY_TIMEOUT = Timeout.ofMinutes(5);
  // An EDR may echo the request, and with it the command and its token: never log more.
  public static final int EDR_LOGGED_BODY_LIMIT = 500;

  private EdrHttpUtils() {}

  // Never sends a request twice: a retried POST could run the payload twice.
  public static CloseableHttpClient edrHttpClient(HttpClientFactory factory, Timeout readTimeout) {
    return factory.httpClientNoRetry(EDR_CONNECT_TIMEOUT, readTimeout);
  }

  // A rate limit is a busy device, a 4xx refuses the call, and after a 5xx the payload may run.
  public static void failOnErrorStatus(
      int status, String errorCode, String detail, String executorName) {
    if (status == HttpStatus.SC_TOO_MANY_REQUESTS) {
      throw ExecutorBusyException.rateLimited(executorName);
    }
    if (status >= HttpStatus.SC_SERVER_ERROR) {
      throw new ExecutorException("HTTP " + status + ": " + detail, executorName);
    }
    if (status >= HttpStatus.SC_CLIENT_ERROR) {
      throw new ExecutorRefusedException(
          "refused the call (HTTP " + (status + " " + errorCode).trim() + ")",
          detail,
          executorName);
    }
  }

  public static void failOnErrorStatus(int status, String detail, String executorName) {
    failOnErrorStatus(status, "", detail, executorName);
  }

  // Nothing is sent before the login succeeds, so any error but a rate limit is a refusal.
  public static void failOnLoginError(int status, String detail, String executorName) {
    if (status == HttpStatus.SC_TOO_MANY_REQUESTS) {
      throw ExecutorBusyException.rateLimited(executorName);
    }
    if (status >= HttpStatus.SC_CLIENT_ERROR) {
      throw new ExecutorRefusedException(
          "authentication failed (HTTP " + status + ")", detail, executorName);
    }
  }

  /** The distinct codes of the errors an EDR answered, as {@code 403, 404}. */
  public static <E> String errorCodes(List<E> errors, Function<E, Integer> code) {
    return errors.stream()
        .map(code)
        .distinct()
        .map(String::valueOf)
        .collect(Collectors.joining(", "));
  }
}

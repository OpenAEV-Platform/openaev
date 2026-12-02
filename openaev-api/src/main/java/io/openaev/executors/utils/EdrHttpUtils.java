package io.openaev.executors.utils;

import static org.apache.commons.lang3.StringUtils.abbreviate;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.net.ssl.SSLHandshakeException;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.util.Timeout;

/** How the EDR clients call their API and read the answers. */
public final class EdrHttpUtils {

  private EdrHttpUtils() {}

  // -- CLIENT: one connection setup for every EDR call --

  // A host that does not answer fails fast: a down EDR API must not hold up the batch.
  public static final Timeout EDR_CONNECT_TIMEOUT = Timeout.ofSeconds(10);
  // A stuck send would hold up the other devices of the batch.
  public static final Timeout EDR_SEND_TIMEOUT = Timeout.ofSeconds(60);
  // Device lists and hunting queries: a big tenant answers slowly.
  public static final Timeout EDR_QUERY_TIMEOUT = Timeout.ofMinutes(5);

  // Never sends a request twice: the payload could run twice.
  public static CloseableHttpClient edrHttpClient(HttpClientFactory factory, Timeout readTimeout) {
    return factory.httpClientNoRetry(EDR_CONNECT_TIMEOUT, readTimeout);
  }

  // -- ANSWERS: what an EDR error status means --

  private static final int LOGGED_TEXT_LIMIT = 500;
  private static final Pattern TOKEN_VALUE = Pattern.compile("(token=\\\\?\")[^\"\\\\]+");
  private static final Pattern ENCODED_TEXT = Pattern.compile("[A-Za-z0-9+/=_-]{64,}");

  // The EDR may send back the command: its token and its encoded form never reach a log.
  public static String loggable(String edrText) {
    if (edrText == null) {
      return null;
    }
    String masked = TOKEN_VALUE.matcher(edrText).replaceAll("$1***");
    return abbreviate(ENCODED_TEXT.matcher(masked).replaceAll("<encoded>"), LOGGED_TEXT_LIMIT);
  }

  // 429: busy, try later. 4xx: the EDR said no. 5xx: the payload may still run.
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

  // Nothing is sent before the login: any error but 429 means no.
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

  // -- ERROR TRACE: what the agent shows when the payload did not leave --

  private static final String NOT_SENT = "The payload could not be sent: ";

  // The request never reached the EDR API.
  private static final Map<Class<? extends Exception>, String> API_DOWN_ERRORS =
      Map.of(
          ConnectException.class, "connection refused",
          ConnectTimeoutException.class, "connection timed out",
          NoRouteToHostException.class, "no route to host",
          UnknownHostException.class, "unknown host",
          SSLHandshakeException.class, "TLS handshake failed");

  /**
   * The message of the error trace, only when we are sure the payload did not leave: the EDR API
   * could not be reached, or the EDR said no. Otherwise empty: the implant will tell.
   */
  public static Optional<String> errorTraceMessage(Throwable error) {
    return apiDownMessage(error).or(() -> refusalMessage(error));
  }

  public static Optional<String> apiDownMessage(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      for (Map.Entry<Class<? extends Exception>, String> apiDown : API_DOWN_ERRORS.entrySet()) {
        if (apiDown.getKey().isInstance(cause)) {
          return Optional.of(
              NOT_SENT + "the EDR API cannot be reached (" + apiDown.getValue() + ")");
        }
      }
    }
    return Optional.empty();
  }

  private static Optional<String> refusalMessage(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof ExecutorRefusedException refused) {
        return Optional.of(NOT_SENT + refused.getReason());
      }
    }
    return Optional.empty();
  }
}

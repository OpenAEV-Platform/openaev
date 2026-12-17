package io.openaev.opencti.service;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * The outcome of the last call this node made to OpenCTI, per tenant.
 *
 * <p>Read by the XTM One health data endpoint ({@code module_link}) so a configured OpenCTI link
 * that fails is visible without reading the logs. Kept in memory: it covers the calls made since
 * this node started, and a node that never called OpenCTI reports no call.
 */
@Component
public class OpenCTILinkMonitor {

  /** Longest error message kept, so a whole GraphQL error payload never lands in a response. */
  static final int MAX_ERROR_LENGTH = 300;

  /**
   * One recorded call.
   *
   * @param at when the call returned
   * @param success whether OpenCTI answered without error
   * @param error the truncated error message of a failed call, {@code null} on success
   */
  public record LastCall(Instant at, boolean success, String error) {}

  private final Map<String, LastCall> lastCalls = new ConcurrentHashMap<>();

  /** Records a successful call for {@code tenantId}; a call with no tenant is not recorded. */
  public void success(String tenantId) {
    if (tenantId != null) {
      lastCalls.put(tenantId, new LastCall(Instant.now(), true, null));
    }
  }

  /** Records a failed call for {@code tenantId}; a call with no tenant is not recorded. */
  public void failure(String tenantId, String error) {
    if (tenantId != null) {
      lastCalls.put(tenantId, new LastCall(Instant.now(), false, truncate(error)));
    }
  }

  /** The last call recorded for {@code tenantId}, empty when this node never called OpenCTI. */
  public Optional<LastCall> lastCall(String tenantId) {
    return tenantId == null ? Optional.empty() : Optional.ofNullable(lastCalls.get(tenantId));
  }

  static String truncate(String error) {
    if (error == null || error.isBlank()) {
      return "unknown error";
    }
    String trimmed = error.strip();
    return trimmed.length() <= MAX_ERROR_LENGTH
        ? trimmed
        : trimmed.substring(0, MAX_ERROR_LENGTH - 3) + "...";
  }
}

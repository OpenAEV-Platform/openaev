package io.openaev.executors.mde.client;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_LOGGED_BODY_LIMIT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_SEND_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.edrHttpClient;
import static io.openaev.executors.utils.EdrHttpUtils.failOnErrorStatus;
import static io.openaev.executors.utils.EdrHttpUtils.failOnLoginError;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;
import static org.apache.commons.lang3.StringUtils.abbreviate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.annotations.VisibleForTesting;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAdvancedQueryResponse;
import io.openaev.executors.mde.model.MdeAuthentication;
import io.openaev.executors.mde.model.MdeDevice;
import io.openaev.executors.mde.model.MdeDeviceListResponse;
import io.openaev.executors.mde.model.MdeMachineAction;
import io.openaev.executors.mde.model.MdeMachineActionListResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.ClientProtocolException;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Service;

@RequiredArgsConstructor
@Service
@Slf4j
public class MdeExecutorClient {

  /** MDE token validity is 1 hour; refresh 5 minutes before expiry. */
  private static final int AUTH_REFRESH_BEFORE_EXPIRY_SECONDS = 300;

  private static final String MACHINES_URI = "/machines";
  private static final String MACHINE_ACTIONS_URI = "/machineactions";
  private static final String ADVANCED_QUERIES_URI = "/advancedqueries/run";
  private static final String ACTIVE_REQUEST_ALREADY_EXISTS = "ActiveRequestAlreadyExists";
  private static final Pattern ERROR_CODE_FORMAT = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

  /**
   * MDE {@code onboardingStatus} of a device that actually runs the Defender sensor and can execute
   * Live Response. Discovered-only devices ({@code CanBeOnboarded}, {@code Unsupported}, {@code
   * InsufficientInfo}) reject {@code runliveresponse} with HTTP 400 {@code
   * ClientVersionNotSupported}, so they must never be synced as OpenAEV assets, otherwise every
   * inject on them fails with a silent timeout.
   */
  private static final String ONBOARDED_STATUS = "Onboarded";

  private final MdeExecutorConfig config;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final HttpClientFactory httpClientFactory;

  private volatile Instant tokenExpiresAt = Instant.EPOCH;
  private volatile String token;

  // -- PUBLIC API --

  /**
   * Returns all active MDE devices without group filter (for tenants with no RBAC device groups).
   */
  public List<MdeDevice> devicesAll() {
    try {
      String filterValue =
          URLEncoder.encode(
              buildDevicesFilter(null, activeSinceThresholdIso()), StandardCharsets.UTF_8);
      String json =
          get(MACHINES_URI + "?$filter=" + filterValue + "&$top=10000", EDR_QUERY_TIMEOUT);
      MdeDeviceListResponse response = objectMapper.readValue(json, new TypeReference<>() {});
      return response.getValue() != null ? response.getValue() : List.of();
    } catch (Exception e) {
      log.error("Error fetching all MDE devices: {}", e.getMessage(), e);
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /**
   * Returns all devices belonging to the given MDE device group (rbacGroupId).
   *
   * <p>The MDE API filters machines by {@code rbacGroupId}. For active machines only, we also
   * filter by {@code lastSeen} within the active threshold, and restrict to genuinely onboarded
   * devices (see {@link #ONBOARDED_STATUS}).
   */
  public List<MdeDevice> devices(String deviceGroupId) {
    try {
      String filterValue =
          URLEncoder.encode(
              buildDevicesFilter(deviceGroupId, activeSinceThresholdIso()), StandardCharsets.UTF_8);
      String json =
          get(MACHINES_URI + "?$filter=" + filterValue + "&$top=10000", EDR_QUERY_TIMEOUT);
      MdeDeviceListResponse response = objectMapper.readValue(json, new TypeReference<>() {});
      return response.getValue() != null ? response.getValue() : List.of();
    } catch (Exception e) {
      log.error("Error fetching MDE devices for group {}: {}", deviceGroupId, e.getMessage(), e);
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /**
   * Runs a Live Response script on a single MDE machine. MDE creates a machine action that executes
   * the script independently; OpenAEV then awaits the implant callback. Throttled dispatch across
   * agents is handled by {@code BatchExecutorContextService}, which schedules these calls in
   * rate-limited batches.
   *
   * @param machineId MDE machine ID (40-char hex)
   * @param scriptName name of the script pre-uploaded to the MDE Live Response Library
   * @param encodedCommand Base64-encoded command string passed as script argument
   * @return the id of the machine action MDE created, or {@code null} when the answer names none
   * @throws ExecutorBusyException when another session is open on the device or the rate limit is
   *     hit
   */
  public String executeAction(
      @NotBlank String machineId, @NotBlank String scriptName, @NotBlank String encodedCommand) {
    try {
      // MDE allows a single Live Response session per machine. Clear any stale Pending action
      // first (e.g. left by a previous dispatch when the machine was offline) so the machine is not
      // permanently blocked. Fresh sessions from concurrent injects are preserved (see threshold).
      cancelStalePendingLiveResponse(machineId);
      Map<String, Object> param1 = new HashMap<>();
      param1.put("key", "ScriptName");
      param1.put("value", scriptName);
      // encodedCommand is raw Base64 — the subprocessor script decodes and executes it directly.
      Map<String, Object> param2 = new HashMap<>();
      param2.put("key", "Args");
      param2.put("value", encodedCommand);

      Map<String, Object> command = new HashMap<>();
      command.put("type", "RunScript");
      command.put("params", List.of(param1, param2));

      Map<String, Object> body = new HashMap<>();
      body.put("Commands", List.of(command));
      body.put("Comment", "OpenAEV payload execution");

      log.debug(
          "Dispatching MDE Live Response RunScript: machineId={}, scriptName='{}'",
          machineId,
          scriptName);
      return readField(
          post(MACHINES_URI + "/" + machineId + "/runliveresponse", body, EDR_SEND_TIMEOUT), "id");
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /**
   * Reads the status of a machine action: {@code Pending}, {@code InProgress}, or one of the
   * terminal {@code Succeeded}, {@code Failed}, {@code Cancelled}, {@code TimeOut}.
   *
   * @return the status, or {@code null} when MDE answered without one (the caller polls again)
   */
  public String getMachineActionStatus(@NotBlank String actionId) {
    try {
      return readField(get(MACHINE_ACTIONS_URI + "/" + actionId, EDR_SEND_TIMEOUT), "status");
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  private String readField(String json, String field) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      String value = objectMapper.readTree(json).path(field).asText(null);
      return value == null || value.isBlank() ? null : value;
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  /**
   * Returns the freshest activity timestamp per device seen in the last {@code windowMinutes},
   * queried from MDE Advanced Hunting (see {@link #buildRecentActivityQuery}). The machines
   * inventory {@code lastSeen} refreshes only on a slow (up to daily) cadence and badly lags real
   * connectivity, so it cannot be used to decide whether a device is currently reachable for Live
   * Response. Advanced Hunting reflects near real-time device activity instead.
   *
   * @return device id → last activity instant, or {@code null} when Advanced Hunting is unavailable
   *     (e.g. the app registration lacks the {@code AdvancedQuery.Read.All} permission), so callers
   *     can fall back to the inventory data.
   */
  public Map<String, Instant> getRecentDeviceActivity(int windowMinutes) {
    try {
      Map<String, Object> body = new HashMap<>();
      body.put("Query", buildRecentActivityQuery(windowMinutes));
      String json = post(ADVANCED_QUERIES_URI, body, EDR_QUERY_TIMEOUT);
      MdeAdvancedQueryResponse response = objectMapper.readValue(json, new TypeReference<>() {});
      if (response.getResults() == null) {
        // No "Results" field means the call did not succeed (error body): treat as unavailable.
        return null;
      }
      Map<String, Instant> activityByDeviceId = new HashMap<>();
      response
          .getResults()
          .forEach(
              row -> {
                if (row.getDeviceId() != null && row.getLastSeen() != null) {
                  try {
                    activityByDeviceId.put(row.getDeviceId(), Instant.parse(row.getLastSeen()));
                  } catch (Exception ignored) {
                    // Skip rows with an unparseable timestamp.
                  }
                }
              });
      return activityByDeviceId;
    } catch (Exception e) {
      log.warn(
          "MDE Advanced Hunting unavailable (add AdvancedQuery.Read.All to the app registration for"
              + " accurate device activity): {}",
          e.getMessage());
      return null;
    }
  }

  // -- PRIVATE --

  /**
   * Builds the Advanced Hunting query returning the latest activity per device. {@code DeviceInfo}
   * alone is a periodic snapshot written about once an hour per device, the same as OpenAEV's 1h
   * active threshold, so a healthy device regularly showed as inactive between two snapshots (gaps
   * of up to 91 minutes measured over a week). Adding the sensor's continuous event streams brings
   * the worst gap between two signals down to about 45 minutes while keeping the query cheap: it
   * only returns one row per device.
   */
  @VisibleForTesting
  static String buildRecentActivityQuery(int windowMinutes) {
    return "union DeviceInfo, DeviceEvents, DeviceNetworkEvents, DeviceProcessEvents"
        + " | where Timestamp > ago("
        + windowMinutes
        + "m) | summarize LastSeen=max(Timestamp) by DeviceId";
  }

  /**
   * Builds the OData {@code $filter} for the {@code /machines} listing. Restricts to devices seen
   * within the active window, optionally scoped to an RBAC device group, and, crucially, to
   * genuinely {@link #ONBOARDED_STATUS onboarded} devices only. MDE's inventory also exposes merely
   * discovered ("CanBeOnboarded") machines that have no Live-Response-capable sensor; syncing them
   * would create OpenAEV assets whose every inject fails with a silent HTTP 400.
   */
  @VisibleForTesting
  static String buildDevicesFilter(String deviceGroupId, String lastSeenThresholdIso) {
    StringBuilder filter = new StringBuilder();
    if (deviceGroupId != null && !deviceGroupId.isBlank()) {
      filter.append("rbacGroupId eq ").append(deviceGroupId.trim()).append(" and ");
    }
    filter.append("lastSeen gt ").append(lastSeenThresholdIso);
    filter.append(" and onboardingStatus eq '").append(ONBOARDED_STATUS).append("'");
    return filter.toString();
  }

  /**
   * ISO-8601 UTC threshold below which a device is considered stale (older than the endpoint delete
   * TTL), formatted for the MDE {@code lastSeen gt} OData clause.
   */
  private static String activeSinceThresholdIso() {
    return DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
        .withZone(ZoneOffset.UTC)
        .format(Instant.now().minusMillis(io.openaev.service.EndpointService.DELETE_TTL));
  }

  /**
   * Cancels stale Pending Live Response actions on a machine before a new dispatch. MDE permits a
   * single Live Response session per machine, so a Pending action left by an earlier dispatch (for
   * instance when the machine was offline and never picked it up) blocks every later inject on that
   * machine. Only actions older than {@code stalePendingThresholdMinutes} are cancelled, so a fresh
   * session from a concurrent inject is never touched. Best-effort: failures are logged and the
   * dispatch still proceeds.
   */
  private void cancelStalePendingLiveResponse(@NotBlank final String machineId) {
    try {
      String filter =
          URLEncoder.encode(
              "machineId eq '" + machineId + "' and type eq 'LiveResponse' and status eq 'Pending'",
              StandardCharsets.UTF_8);
      String json = get(MACHINE_ACTIONS_URI + "?$filter=" + filter + "&$top=50", EDR_SEND_TIMEOUT);
      MdeMachineActionListResponse response =
          objectMapper.readValue(json, new TypeReference<>() {});
      if (response.getValue() == null || response.getValue().isEmpty()) {
        return;
      }
      Integer thresholdMinutes = config.getStalePendingThresholdMinutes();
      long thresholdSeconds =
          (thresholdMinutes != null
                  ? thresholdMinutes
                  : MdeExecutorConfig.DEFAULT_STALE_PENDING_THRESHOLD_MINUTES)
              * 60L;
      Instant staleBefore = Instant.now().minusSeconds(thresholdSeconds);
      for (MdeMachineAction action : response.getValue()) {
        if (isStalePendingAction(action, staleBefore)) {
          cancelMachineAction(action.getId());
        }
      }
    } catch (Exception e) {
      // Best-effort cleanup: never let a failure here block the actual dispatch below.
      log.warn(
          "Could not clear stale pending Live Response on machine {}: {}",
          machineId,
          e.getMessage());
    }
  }

  private static boolean isStalePendingAction(MdeMachineAction action, Instant staleBefore) {
    if (action.getId() == null || action.getCreationDateTimeUtc() == null) {
      return false;
    }
    try {
      return Instant.parse(action.getCreationDateTimeUtc()).isBefore(staleBefore);
    } catch (DateTimeParseException e) {
      return false;
    }
  }

  private void cancelMachineAction(@NotBlank final String actionId) throws IOException {
    Map<String, Object> body = new HashMap<>();
    body.put("Comment", "OpenAEV: cancel stale pending Live Response blocking new sessions");
    post(MACHINE_ACTIONS_URI + "/" + actionId + "/cancel", body, EDR_SEND_TIMEOUT);
    log.info("Cancelled stale pending MDE Live Response action {}", actionId);
  }

  private String get(@NotBlank final String uri, Timeout timeout) throws IOException {
    ensureValidToken();
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, timeout)) {
      HttpGet httpGet = new HttpGet(config.getApiUrl() + uri);
      httpGet.addHeader("Authorization", "Bearer " + token);
      httpGet.addHeader("Accept", "application/json");
      return httpClient.execute(
          httpGet,
          response -> {
            int code = response.getCode();
            String respBody =
                response.getEntity() != null ? EntityUtils.toString(response.getEntity()) : "";
            // Surface non-2xx GETs: an empty/error body used to blow up downstream as an opaque
            // Jackson "No content to map" error, hiding the real HTTP cause (see post() for the
            // same pattern). Values are inlined so the code/body survive log pipelines that drop
            // structured SLF4J arguments.
            if (code < 200 || code >= 300) {
              log.error(
                  "MDE API GET "
                      + uri
                      + " failed: HTTP "
                      + code
                      + " body="
                      + abbreviate(respBody, EDR_LOGGED_BODY_LIMIT));
            }
            return respBody;
          });
    } catch (IOException e) {
      throw new ClientProtocolException("Unexpected response for request on: " + uri, e);
    }
  }

  private String post(
      @NotBlank final String uri, @NotNull final Map<String, Object> body, Timeout timeout)
      throws IOException {
    ensureValidToken();
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, timeout)) {
      HttpPost httpPost = new HttpPost(config.getApiUrl() + uri);
      httpPost.addHeader("Authorization", "Bearer " + token);
      httpPost.addHeader("Content-Type", "application/json");
      httpPost.setEntity(new StringEntity(objectMapper.writeValueAsString(body)));
      return httpClient.execute(
          httpPost,
          response -> {
            int code = response.getCode();
            String respBody =
                response.getEntity() != null ? EntityUtils.toString(response.getEntity()) : "";
            // MDE returns non-2xx (e.g. 403 DisallowedOperation when a device has no automation
            // level, 400 OsPlatformNotSupported) with an error body. Surface it instead of
            // silently discarding the response, otherwise the inject stays PENDING with no clue.
            // The values are inlined in the message (not SLF4J placeholders) so the HTTP code and
            // MDE error body remain visible in log pipelines that drop structured arguments.
            if (code < 200 || code >= 300) {
              String failure =
                  "MDE API POST "
                      + uri
                      + " failed: HTTP "
                      + code
                      + " body="
                      + abbreviate(respBody, EDR_LOGGED_BODY_LIMIT);
              String errorCode = errorCode(respBody);
              // MDE runs one Live Response session per device.
              if (ACTIVE_REQUEST_ALREADY_EXISTS.equals(errorCode)) {
                throw new ExecutorBusyException(failure, MDE_EXECUTOR_NAME);
              }
              failOnErrorStatus(code, errorCode, failure, MDE_EXECUTOR_NAME);
            }
            return respBody;
          });
    } catch (IOException e) {
      throw new ClientProtocolException("Unexpected response for request on: " + uri, e);
    }
  }

  // The short code of an MDE error, such as DisallowedOperation; empty when the body has none.
  // It is shown on the inject, and a proxy in front of the API can answer any text.
  private String errorCode(String body) {
    try {
      String code = objectMapper.readTree(body).path("error").path("code").asText();
      return ERROR_CODE_FORMAT.matcher(code).matches() ? code : "";
    } catch (JsonProcessingException e) {
      return "";
    }
  }

  private void ensureValidToken() throws IOException {
    if (Instant.now().isAfter(tokenExpiresAt.minusSeconds(AUTH_REFRESH_BEFORE_EXPIRY_SECONDS))) {
      synchronized (this) {
        if (Instant.now()
            .isAfter(tokenExpiresAt.minusSeconds(AUTH_REFRESH_BEFORE_EXPIRY_SECONDS))) {
          authenticate();
        }
      }
    }
  }

  private void authenticate() throws IOException {
    String tokenUrl = config.getAuthUrl() + "/" + config.getAzureTenantId() + "/oauth2/v2.0/token";
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, EDR_SEND_TIMEOUT)) {
      HttpPost httpPost = new HttpPost(tokenUrl);
      httpPost.addHeader("Content-Type", "application/x-www-form-urlencoded");
      List<NameValuePair> params = new ArrayList<>();
      params.add(new BasicNameValuePair("client_id", config.getClientId()));
      params.add(new BasicNameValuePair("client_secret", config.getClientSecret()));
      params.add(
          new BasicNameValuePair("scope", "https://api.securitycenter.microsoft.com/.default"));
      params.add(new BasicNameValuePair("grant_type", "client_credentials"));
      httpPost.setEntity(new UrlEncodedFormEntity(params));
      String jsonResponse =
          httpClient.execute(
              httpPost,
              response -> {
                String body = EntityUtils.toString(response.getEntity());
                failOnLoginError(response.getCode(), "login: " + body, MDE_EXECUTOR_NAME);
                return body;
              });
      MdeAuthentication auth = objectMapper.readValue(jsonResponse, new TypeReference<>() {});
      if (auth.getAccess_token() == null || auth.getAccess_token().isBlank()) {
        throw new ExecutorRefusedException(
            "authentication failed",
            "empty access_token. Check client_id, client_secret and azure_tenant_id configuration.",
            MDE_EXECUTOR_NAME);
      }
      if (auth.getExpires_in() <= 0) {
        throw new ExecutorRefusedException(
            "authentication failed",
            "invalid expires_in=" + auth.getExpires_in(),
            MDE_EXECUTOR_NAME);
      }
      token = auth.getAccess_token();
      tokenExpiresAt = Instant.now().plusSeconds(auth.getExpires_in());
    } catch (IOException e) {
      throw new ClientProtocolException("MDE authentication failed", e);
    }
  }
}

package io.openaev.executors.mde.client;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_SEND_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.failOnErrorStatus;
import static io.openaev.executors.utils.EdrHttpUtils.failOnLoginError;
import static io.openaev.executors.utils.EdrHttpUtils.loggable;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.annotations.VisibleForTesting;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.edr.EdrAccessToken;
import io.openaev.executors.edr.EdrAccessToken.NewToken;
import io.openaev.executors.edr.EdrHttpClient;
import io.openaev.executors.edr.EdrHttpClient.Response;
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
import io.openaev.service.EndpointService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.Closeable;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class MdeExecutorClient implements Closeable {

  private static final String MACHINES_URI = "/machines";
  private static final String MACHINE_ACTIONS_URI = "/machineactions";
  private static final String STALE_PENDING_COMMENT = "OpenAEV: cancel stale pending Live Response";
  private static final String THRESHOLD_COMMENT = "OpenAEV: inject execution threshold reached";
  private static final String BUSY_COMMENT = "OpenAEV: session held the device past the busy limit";
  private static final String OPENAEV_COMMENT_PREFIX = "OpenAEV";
  private static final List<String> ACTIVE_STATUSES = List.of("Pending", "InProgress");
  private static final String ADVANCED_QUERIES_URI = "/advancedqueries/run";
  private static final String ACTIVE_REQUEST_ALREADY_EXISTS = "ActiveRequestAlreadyExists";
  private static final Pattern ERROR_CODE_FORMAT = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

  // Only onboarded devices run Live Response: the others refuse every inject (HTTP 400).
  private static final String ONBOARDED_STATUS = "Onboarded";

  private final MdeExecutorConfig config;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final EdrHttpClient http;

  private final EdrAccessToken token = new EdrAccessToken(this::login);

  public MdeExecutorClient(MdeExecutorConfig config, HttpClientFactory httpClientFactory) {
    this.config = config;
    this.http = new EdrHttpClient(httpClientFactory);
  }

  @Override
  public void close() throws IOException {
    http.close();
  }

  // -- DEVICES --

  /** The active devices of every group. */
  public List<MdeDevice> devicesAll() {
    return activeDevices(null);
  }

  /** The active devices of one MDE group. */
  public List<MdeDevice> devices(String deviceGroupId) {
    return activeDevices(deviceGroupId);
  }

  private List<MdeDevice> activeDevices(String deviceGroupId) {
    try {
      String filterValue =
          URLEncoder.encode(
              buildDevicesFilter(deviceGroupId, lastSeenThresholdIso()), StandardCharsets.UTF_8);
      String json =
          get(MACHINES_URI + "?$filter=" + filterValue + "&$top=10000", EDR_QUERY_TIMEOUT);
      MdeDeviceListResponse response = objectMapper.readValue(json, new TypeReference<>() {});
      return response.getValue() != null ? response.getValue() : List.of();
    } catch (Exception e) {
      log.error("Error fetching MDE devices (group {}): {}", deviceGroupId, e.getMessage(), e);
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /** Keeps the onboarded devices seen recently, in the group when one is given. */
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

  // Devices not seen since this date are about to be deleted from OpenAEV.
  private static String lastSeenThresholdIso() {
    return DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
        .withZone(ZoneOffset.UTC)
        .format(Instant.now().minusMillis(EndpointService.DELETE_TTL));
  }

  /**
   * The last activity of each device in the last {@code windowMinutes}, from Advanced Hunting.
   *
   * @return null when Advanced Hunting is not allowed (missing AdvancedQuery.Read.All)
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

  // DeviceInfo alone is written once an hour: the event tables bring the gap down to 45 min.
  @VisibleForTesting
  static String buildRecentActivityQuery(int windowMinutes) {
    return "union DeviceInfo, DeviceEvents, DeviceNetworkEvents, DeviceProcessEvents"
        + " | where Timestamp > ago("
        + windowMinutes
        + "m) | summarize LastSeen=max(Timestamp) by DeviceId";
  }

  // -- LIVE RESPONSE --

  /**
   * Runs the script on one device with Live Response.
   *
   * @return the id of the action MDE created, or null when MDE gives none
   * @throws ExecutorBusyException when another session is open on the device, or too many calls
   */
  public String executeAction(
      @NotBlank String deviceId, @NotBlank String scriptName, @NotBlank String encodedCommand) {
    try {
      cancelStalePendingLiveResponse(deviceId);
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
          "Dispatching MDE Live Response RunScript: deviceId={}, scriptName='{}'",
          deviceId,
          scriptName);
      return readField(
          post(MACHINES_URI + "/" + deviceId + "/runliveresponse", body, EDR_SEND_TIMEOUT), "id");
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /**
   * The status of an action: Pending, InProgress, Succeeded, Failed, Cancelled or TimeOut.
   *
   * @return null when MDE gives none: the caller asks again later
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
   * Cancels old Pending sessions on the device: MDE allows one session per device, so a session the
   * device never picked up would block every later inject. Recent sessions are kept. A failure here
   * is only logged.
   */
  private void cancelStalePendingLiveResponse(@NotBlank final String deviceId) {
    try {
      String filter =
          URLEncoder.encode(
              "machineId eq '" + deviceId + "' and type eq 'LiveResponse' and status eq 'Pending'",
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
          cancelMachineAction(action.getId(), STALE_PENDING_COMMENT);
        }
      }
    } catch (Exception e) {
      // Best-effort cleanup: never let a failure here block the actual dispatch below.
      log.warn(
          "Could not clear stale pending Live Response on device {}: {}", deviceId, e.getMessage());
    }
  }

  /**
   * The Live Response session that keeps the device busy (Pending or InProgress), the oldest first.
   *
   * @return empty when MDE lists none
   */
  public Optional<MdeMachineAction> activeLiveResponse(@NotBlank String deviceId) {
    List<MdeMachineAction> active = new ArrayList<>();
    for (String status : ACTIVE_STATUSES) {
      active.addAll(liveResponses(deviceId, status));
    }
    return active.stream()
        .filter(action -> action.getId() != null)
        .min(
            Comparator.comparing(
                MdeMachineAction::getCreationDateTimeUtc,
                Comparator.nullsLast(Comparator.naturalOrder())));
  }

  private List<MdeMachineAction> liveResponses(String deviceId, String status) {
    try {
      String filter =
          URLEncoder.encode(
              "machineId eq '"
                  + deviceId
                  + "' and type eq 'LiveResponse' and status eq '"
                  + status
                  + "'",
              StandardCharsets.UTF_8);
      String json = get(MACHINE_ACTIONS_URI + "?$filter=" + filter + "&$top=50", EDR_SEND_TIMEOUT);
      if (json == null || json.isBlank()) {
        return List.of();
      }
      MdeMachineActionListResponse response =
          objectMapper.readValue(json, new TypeReference<>() {});
      return response.getValue() == null ? List.of() : response.getValue();
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  /** Whether OpenAEV requested this action: only those may be cancelled by OpenAEV. */
  public static boolean isOpenAevAction(MdeMachineAction action) {
    return action.getRequestorComment() != null
        && action.getRequestorComment().startsWith(OPENAEV_COMMENT_PREFIX);
  }

  /** Cancels a session OpenAEV requested that held the device past the busy limit. */
  public void cancelBusySession(@NotBlank String actionId) {
    try {
      cancelMachineAction(actionId, BUSY_COMMENT);
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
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

  /** Cancels an action OpenAEV started. Throws {@link ExecutorException} when MDE refuses. */
  public void cancelAtThreshold(@NotBlank String actionId) {
    try {
      cancelMachineAction(actionId, THRESHOLD_COMMENT);
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), MDE_EXECUTOR_NAME);
    }
  }

  private void cancelMachineAction(@NotBlank final String actionId, String comment)
      throws IOException {
    Map<String, Object> body = new HashMap<>();
    body.put("Comment", comment);
    post(MACHINE_ACTIONS_URI + "/" + actionId + "/cancel", body, EDR_SEND_TIMEOUT);
    log.info("Cancelled MDE action {}: {}", actionId, comment);
  }

  // -- HTTP --

  // A failed GET is only logged: its caller reads an empty response.
  private String get(@NotBlank final String uri, Timeout timeout) throws IOException {
    HttpGet httpGet = new HttpGet(config.getApiUrl() + uri);
    httpGet.addHeader("Authorization", "Bearer " + token.value());
    httpGet.addHeader("Accept", "application/json");
    Response response = http.send(httpGet, timeout);
    if (!response.isSuccess()) {
      log.error(failure("GET", uri, response));
    }
    return response.body();
  }

  private String post(
      @NotBlank final String uri, @NotNull final Map<String, Object> body, Timeout timeout)
      throws IOException {
    HttpPost httpPost = new HttpPost(config.getApiUrl() + uri);
    httpPost.addHeader("Authorization", "Bearer " + token.value());
    httpPost.addHeader("Content-Type", "application/json");
    httpPost.setEntity(new StringEntity(objectMapper.writeValueAsString(body)));
    Response response = http.send(httpPost, timeout);
    if (!response.isSuccess()) {
      String failure = failure("POST", uri, response);
      String errorCode = errorCode(response.body());
      // MDE runs one Live Response session per device.
      if (ACTIVE_REQUEST_ALREADY_EXISTS.equals(errorCode)) {
        throw new ExecutorBusyException(failure, MDE_EXECUTOR_NAME);
      }
      failOnErrorStatus(response.status(), errorCode, failure, MDE_EXECUTOR_NAME);
    }
    return response.body();
  }

  // Built as one string: some log tools drop the {} values.
  private static String failure(String method, String uri, Response response) {
    return "MDE API "
        + method
        + " "
        + uri
        + " failed: HTTP "
        + response.status()
        + " body="
        + loggable(response.body());
  }

  // The MDE error code, like DisallowedOperation, or empty. It is shown on the inject, so only a
  // short code is kept.
  private String errorCode(String body) {
    try {
      String code = objectMapper.readTree(body).path("error").path("code").asText();
      return ERROR_CODE_FORMAT.matcher(code).matches() ? code : "";
    } catch (JsonProcessingException e) {
      return "";
    }
  }

  private NewToken login() throws IOException {
    String tokenUrl = config.getAuthUrl() + "/" + config.getAzureTenantId() + "/oauth2/v2.0/token";
    HttpPost httpPost = new HttpPost(tokenUrl);
    httpPost.addHeader("Content-Type", "application/x-www-form-urlencoded");
    List<NameValuePair> params = new ArrayList<>();
    params.add(new BasicNameValuePair("client_id", config.getClientId()));
    params.add(new BasicNameValuePair("client_secret", config.getClientSecret()));
    params.add(
        new BasicNameValuePair("scope", "https://api.securitycenter.microsoft.com/.default"));
    params.add(new BasicNameValuePair("grant_type", "client_credentials"));
    httpPost.setEntity(new UrlEncodedFormEntity(params));
    Response response = http.send(httpPost, EDR_SEND_TIMEOUT);
    failOnLoginError(response.status(), "login: " + response.body(), MDE_EXECUTOR_NAME);
    MdeAuthentication auth = objectMapper.readValue(response.body(), new TypeReference<>() {});
    if (auth.getAccess_token() == null || auth.getAccess_token().isBlank()) {
      throw new ExecutorRefusedException(
          "authentication failed",
          "empty access_token. Check client_id, client_secret and azure_tenant_id configuration.",
          MDE_EXECUTOR_NAME);
    }
    if (auth.getExpires_in() <= 0) {
      throw new ExecutorRefusedException(
          "authentication failed", "invalid expires_in=" + auth.getExpires_in(), MDE_EXECUTOR_NAME);
    }
    return new NewToken(auth.getAccess_token(), auth.getExpires_in());
  }
}

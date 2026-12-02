package io.openaev.executors.crowdstrike.client;

import static io.openaev.executors.utils.EdrHttpUtils.EDR_LOGGED_BODY_LIMIT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_SEND_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.edrHttpClient;
import static io.openaev.executors.utils.EdrHttpUtils.errorCodes;
import static io.openaev.executors.utils.EdrHttpUtils.failOnErrorStatus;
import static io.openaev.executors.utils.EdrHttpUtils.failOnLoginError;
import static io.openaev.integration.impl.executors.crowdstrike.CrowdStrikeExecutorIntegration.CROWDSTRIKE_EXECUTOR_NAME;
import static org.apache.commons.lang3.StringUtils.abbreviate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.crowdstrike.config.CrowdStrikeExecutorConfig;
import io.openaev.executors.crowdstrike.model.*;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.service.EndpointService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.stereotype.Service;

@RequiredArgsConstructor
@Service
@Slf4j
public class CrowdStrikeExecutorClient {

  private static final Integer AUTH_TIMEOUT = 300;
  private static final String OAUTH_URI = "/oauth2/token";
  private static final String HOST_GROUPS_URI = "/devices/entities/host-groups/v1";
  private static final String ENDPOINTS_URI = "/devices/combined/host-group-members/v1";
  private static final String SESSION_URI = "/real-time-response/entities/sessions/v1";
  private static final String REAL_TIME_RESPONSE_URI =
      "/real-time-response/entities/active-responder-command/v1";

  private final CrowdStrikeExecutorConfig config;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final HttpClientFactory httpClientFactory;

  private Instant lastAuthentication = Instant.now().minusSeconds(AUTH_TIMEOUT);
  private String token;

  // -- ENDPOINTS --

  public List<CrowdStrikeDevice> devices(String hostGroup) {
    try {
      int offset = 0;
      List<CrowdStrikeDevice> hosts = new ArrayList<>();
      ResourcesHosts partialResults = getResourcesHosts(offset, hostGroup);
      throwIfCrowdStrikeErrors(
          "devices",
          "hostGroupId=" + hostGroup,
          partialResults.getErrors(),
          partialResults.getMeta() == null ? null : partialResults.getMeta().getTraceId());
      if (partialResults.getResources() == null) {
        return hosts;
      }
      hosts.addAll(partialResults.getResources());
      int numberOfExecution =
          Math.ceilDiv(
              partialResults.getMeta().getPagination().getTotal(),
              partialResults.getMeta().getPagination().getLimit());
      for (int callNumber = 1; callNumber < numberOfExecution; callNumber += 1) {
        offset += partialResults.getMeta().getPagination().getLimit();
        partialResults = getResourcesHosts(offset, hostGroup);
        throwIfCrowdStrikeErrors(
            "devices",
            "hostGroupId=" + hostGroup + ", offset=" + offset,
            partialResults.getErrors(),
            partialResults.getMeta() == null ? null : partialResults.getMeta().getTraceId());
        if (partialResults.getResources() == null) {
          return hosts;
        }
        hosts.addAll(partialResults.getResources());
      }
      return hosts;
    } catch (Exception e) {
      log.error(String.format("Unexpected error occurred. Error: %s", e.getMessage()), e);
      throw new ExecutorException(e, e.getMessage(), CROWDSTRIKE_EXECUTOR_NAME);
    }
  }

  private ResourcesHosts getResourcesHosts(int offset, String hostGroup) {
    final String formattedDateTime =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC)
            .format(Instant.now().minusMillis(EndpointService.DELETE_TTL));
    String fqlFilter =
        URLEncoder.encode(
            "last_seen:>'" + formattedDateTime + "'+hostname:!null", StandardCharsets.UTF_8);
    String jsonResponse;
    try {
      jsonResponse =
          this.get(
              ENDPOINTS_URI
                  + "?id="
                  + hostGroup
                  + "&limit=5000"
                  + "&offset="
                  + offset
                  + "&filter="
                  + fqlFilter);
      return this.objectMapper.readValue(jsonResponse, new TypeReference<>() {});
    } catch (Exception e) {
      log.error(
          String.format(
              "Error occurred during Crowdstrike getResourcesHosts API request. Error: %s",
              e.getMessage()),
          e);
      throw new ExecutorException(e, e.getMessage(), CROWDSTRIKE_EXECUTOR_NAME);
    }
  }

  public ResourcesGroups hostGroup(String hostGroup) {
    try {
      String jsonResponse = this.get(HOST_GROUPS_URI + "?ids=" + hostGroup);
      ResourcesGroups resourcesGroups =
          this.objectMapper.readValue(jsonResponse, new TypeReference<>() {});
      throwIfCrowdStrikeErrors(
          "hostGroup",
          "hostGroupId=" + hostGroup,
          resourcesGroups.getErrors(),
          resourcesGroups.getMeta() == null ? null : resourcesGroups.getMeta().getTraceId());
      return resourcesGroups;
    } catch (Exception e) {
      log.error(
          String.format(
              "Error occurred during Crowdstrike hostGroup API request. Error: %s", e.getMessage()),
          e);
      throw new ExecutorException(e, e.getMessage(), CROWDSTRIKE_EXECUTOR_NAME);
    }
  }

  // -- ACTIONS --

  public void executeAction(String deviceId, String scriptName, String command) {
    CrowdStrikeSession session = openSession(deviceId);
    try {
      Map<String, Object> bodyCommand = new HashMap<>();
      bodyCommand.put("session_id", session.getSession_id());
      bodyCommand.put("base_command", "runscript");
      bodyCommand.put(
          "command_string",
          "runscript -CloudFile=\""
              + scriptName
              + "\"  -CommandLine=```'{\"command\":\""
              + command
              + "\"}'```");
      this.post(REAL_TIME_RESPONSE_URI, bodyCommand, deviceId);
    } catch (IOException e) {
      throw new ExecutorException(e, e.getMessage(), CROWDSTRIKE_EXECUTOR_NAME);
    }
  }

  // -- SESSIONS --

  // The command has not left yet: whatever fails here, nothing runs on the device.
  private CrowdStrikeSession openSession(String deviceId) {
    CrowdStrikeSession session;
    try {
      Map<String, Object> bodySession = new HashMap<>();
      bodySession.put("device_id", deviceId);
      bodySession.put("queue_offline", false);
      String jsonSessionResponse = this.post(SESSION_URI, bodySession, deviceId);
      ResourcesSession sessions =
          this.objectMapper.readValue(jsonSessionResponse, new TypeReference<>() {});
      session = sessions.getResources().getFirst();
    } catch (ExecutorRefusedException | ExecutorBusyException e) {
      throw e;
    } catch (IOException | RuntimeException e) {
      throw new ExecutorRefusedException(
          e, "cannot open a session on the device", CROWDSTRIKE_EXECUTOR_NAME);
    }
    if (session == null) {
      throw new ExecutorRefusedException(
          "cannot open a session on the device",
          "no session returned for device " + deviceId,
          CROWDSTRIKE_EXECUTOR_NAME);
    }
    return session;
  }

  // -- PRIVATE --

  private String get(@NotBlank final String uri) throws IOException {
    if (this.lastAuthentication.isBefore(Instant.now().minusSeconds(AUTH_TIMEOUT))) {
      this.authenticate();
    }
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, EDR_QUERY_TIMEOUT)) {
      HttpGet httpGet = new HttpGet(this.config.getApiUrl() + uri);
      // Headers
      httpGet.addHeader("Authorization", "Bearer " + this.token);
      return httpClient.execute(httpGet, response -> EntityUtils.toString(response.getEntity()));
    } catch (IOException e) {
      throw new ClientProtocolException("Unexpected response for request on: " + uri, e);
    }
  }

  private String post(
      @NotBlank final String uri, @NotNull final Map<String, Object> body, String deviceId)
      throws IOException {
    if (this.lastAuthentication.isBefore(Instant.now().minusSeconds(AUTH_TIMEOUT))) {
      this.authenticate();
    }
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, EDR_SEND_TIMEOUT)) {
      HttpPost httpPost = new HttpPost(this.config.getApiUrl() + uri);
      // Headers
      httpPost.addHeader("Authorization", "Bearer " + this.token);
      httpPost.addHeader("content-type", "application/json");
      // Body
      StringEntity entity = new StringEntity(this.objectMapper.writeValueAsString(body));
      httpPost.setEntity(entity);
      String responseEntity =
          httpClient.execute(
              httpPost,
              response -> {
                String responseBody = EntityUtils.toString(response.getEntity());
                failOnErrorStatus(
                    response.getCode(),
                    "POST "
                        + uri
                        + " (deviceId="
                        + deviceId
                        + "): "
                        + abbreviate(responseBody, EDR_LOGGED_BODY_LIMIT),
                    CROWDSTRIKE_EXECUTOR_NAME);
                return responseBody;
              });
      ResourcesGroups resourcesGroups =
          this.objectMapper.readValue(responseEntity, new TypeReference<>() {});
      throwIfCrowdStrikeErrors(
          "POST " + uri,
          "deviceId=" + deviceId,
          resourcesGroups.getErrors(),
          resourcesGroups.getMeta() != null ? resourcesGroups.getMeta().getTraceId() : null);
      return responseEntity;
    } catch (IOException e) {
      throw new ClientProtocolException(
          "Unexpected response for request on: " + uri + " (deviceId=" + deviceId + ")", e);
    }
  }

  private void authenticate() throws IOException {
    try (CloseableHttpClient httpClient = edrHttpClient(httpClientFactory, EDR_SEND_TIMEOUT)) {
      HttpPost httpPost = new HttpPost(this.config.getApiUrl() + OAUTH_URI);
      // Headers
      httpPost.addHeader("content-type", "application/x-www-form-urlencoded");
      // Body
      List<NameValuePair> params = new ArrayList<>();
      params.add(new BasicNameValuePair("client_id", this.config.getClientId()));
      params.add(new BasicNameValuePair("client_secret", this.config.getClientSecret()));
      params.add(new BasicNameValuePair("grant_type", "client_credentials"));
      httpPost.setEntity(new UrlEncodedFormEntity(params));
      String jsonResponse =
          httpClient.execute(
              httpPost,
              response -> {
                String body = EntityUtils.toString(response.getEntity());
                failOnLoginError(response.getCode(), "login: " + body, CROWDSTRIKE_EXECUTOR_NAME);
                return body;
              });
      Authentication auth = this.objectMapper.readValue(jsonResponse, new TypeReference<>() {});
      if (auth.getErrors() != null && !auth.getErrors().isEmpty()) {
        StringBuilder msg =
            new StringBuilder(
                "Crowdstrike authentication failed: the token could not be obtained (expired or"
                    + " invalid credentials).");
        for (CrowdstrikeError error : auth.getErrors()) {
          msg.append("\nCode: ")
              .append(error.getCode())
              .append(", message: ")
              .append(error.getMessage())
              .append(".");
        }
        throw new ExecutorRefusedException(
            "authentication failed (code "
                + errorCodes(auth.getErrors(), CrowdstrikeError::getCode)
                + ")",
            msg.toString(),
            CROWDSTRIKE_EXECUTOR_NAME);
      }
      if (auth.getAccess_token() == null || auth.getAccess_token().isBlank()) {
        throw new ExecutorRefusedException(
            "authentication failed",
            "no access token returned (expired or invalid credentials)",
            CROWDSTRIKE_EXECUTOR_NAME);
      }
      this.token = auth.getAccess_token();
      this.lastAuthentication = Instant.now();
    } catch (IOException e) {
      throw new ClientProtocolException("Unexpected response", e);
    }
  }

  private void throwIfCrowdStrikeErrors(
      String endpoint, String context, List<CrowdstrikeError> errors, String traceId) {
    if (errors == null || errors.isEmpty()) {
      return;
    }
    StringBuilder message =
        new StringBuilder(
            "Crowdstrike API returned business errors for endpoint "
                + endpoint
                + " ("
                + context
                + ")");
    if (traceId != null && !traceId.isBlank()) {
      message.append(" [trace_id=").append(traceId).append("]");
    }
    for (CrowdstrikeError error : errors) {
      message
          .append("\nCode: ")
          .append(error.getCode())
          .append(", message: ")
          .append(error.getMessage())
          .append(".");
    }
    throw new ExecutorRefusedException(
        "refused the call (code " + errorCodes(errors, CrowdstrikeError::getCode) + ")",
        message.toString(),
        CROWDSTRIKE_EXECUTOR_NAME);
  }
}

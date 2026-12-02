package io.openaev.executors.mde.client;

import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.EdrHttpUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import java.io.IOException;
import java.util.List;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;

class MdeExecutorClientHttpTest {

  private static final Answer<Object> AUTHENTICATED =
      reply(200, "{\"access_token\":\"token\",\"expires_in\":3600}");
  private static final Answer<Object> NO_PENDING_ACTION = reply(200, "{\"value\":[]}");

  private final MdeExecutorConfig config = mock(MdeExecutorConfig.class);
  private final HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
  private final CloseableHttpClient httpClient = mock(CloseableHttpClient.class);
  private final MdeExecutorClient client = new MdeExecutorClient(config, httpClientFactory);

  @BeforeEach
  void setUp() {
    when(config.getApiUrl()).thenReturn("https://mde.example/api");
    when(config.getAuthUrl()).thenReturn("https://login.example");
    when(config.getAzureTenantId()).thenReturn("azure-tenant");
    when(config.getClientId()).thenReturn("client-id");
    when(config.getClientSecret()).thenReturn("client-secret");
    when(config.getStalePendingThresholdMinutes()).thenReturn(30);
    givenEdrHttpClient(httpClientFactory, httpClient);
  }

  // The response timeout of each call, in order: the login, then the EDR calls.
  @SuppressWarnings("unchecked")
  private List<Timeout> responseTimeouts() throws IOException {
    ArgumentCaptor<HttpUriRequestBase> requests = ArgumentCaptor.forClass(HttpUriRequestBase.class);
    verify(httpClient, atLeastOnce())
        .execute(requests.capture(), (HttpClientResponseHandler<Object>) any());
    return requests.getAllValues().stream()
        .map(request -> request.getConfig().getResponseTimeout())
        .toList();
  }

  private void runScript() {
    client.executeAction("machine-1", "script.ps1", "d2hvYW1p");
  }

  @Test
  @DisplayName("Cancels a stale pending session, then sends the script, within the send timeout")
  void given_stalePendingAction_should_cancelItThenSend() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        reply(
            200,
            "{\"value\":[{\"id\":\"action-1\",\"creationDateTimeUtc\":\"2020-01-01T00:00:00Z\"}]}"),
        reply(201, "{}"),
        reply(201, "{}"));

    // Act
    runScript();

    // Assert
    assertThat(responseTimeouts()).hasSize(4).containsOnly(EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Lists devices and their activity within the query timeout")
  void given_listings_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(200, "{\"value\":[],\"Results\":[]}"));

    // Act
    client.devicesAll();
    client.devices("367");
    client.getRecentDeviceActivity(60);

    // Assert
    assertThat(responseTimeouts())
        .containsExactly(EDR_SEND_TIMEOUT, EDR_QUERY_TIMEOUT, EDR_QUERY_TIMEOUT, EDR_QUERY_TIMEOUT);
    verify(httpClientFactory, times(1)).httpClientNoRetry(any(Timeout.class), any(Timeout.class));
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {"429|{}", "400|{\"error\":{\"code\":\"ActiveRequestAlreadyExists\"}}"})
  @DisplayName("Treats a rate limit or an open session as a busy device")
  void given_busyDevice_should_beBusy(int code, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, NO_PENDING_ACTION, reply(code, body));

    // Act & Assert
    assertThatThrownBy(this::runScript).isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Refuses the script with the MDE error code, never its message")
  void given_clientError_should_refuseWithErrorCode() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        NO_PENDING_ACTION,
        reply(403, "{\"error\":{\"code\":\"DisallowedOperation\",\"message\":\"token-123\"}}"));

    // Act & Assert
    assertRefused(
        this::runScript, MDE_EXECUTOR_NAME + " refused the call (HTTP 403 DisallowedOperation)");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"Bad Request", "{\"error\":{\"code\":\"<script>alert(1)</script>\"}}"})
  @DisplayName("Refuses the script with the HTTP status alone when the body has no valid code")
  void given_clientErrorWithoutValidCode_should_refuseWithStatus(String body) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, NO_PENDING_ACTION, reply(400, body));

    // Act & Assert
    assertRefused(this::runScript, MDE_EXECUTOR_NAME + " refused the call (HTTP 400)");
  }

  @Test
  @DisplayName("Does not call a server error a refusal")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, NO_PENDING_ACTION, reply(503, "{}"));

    // Act & Assert
    assertNotRefused(this::runScript);
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "200|{\"access_token\":\"\"}|authentication failed",
        "200|{\"access_token\":\"token\",\"expires_in\":0}|authentication failed",
        "503|<html>Service Unavailable</html>|authentication failed (HTTP 503)"
      })
  @DisplayName("Refuses the script when the login fails, since nothing was sent")
  void given_failedLogin_should_refuse(int status, String body, String reason) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, body));

    // Act & Assert
    assertRefused(this::runScript, MDE_EXECUTOR_NAME + " " + reason);
  }
}

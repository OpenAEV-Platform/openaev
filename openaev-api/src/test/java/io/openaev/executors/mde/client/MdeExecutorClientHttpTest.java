package io.openaev.executors.mde.client;

import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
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
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeMachineAction;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.entity.EntityUtils;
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
    givenEdrHttpClient(httpClientFactory, httpClient);
  }

  // The path of each call, in order: the login, then the EDR calls.
  @SuppressWarnings("unchecked")
  private List<String> requestPaths() throws IOException {
    ArgumentCaptor<HttpUriRequestBase> requests = ArgumentCaptor.forClass(HttpUriRequestBase.class);
    verify(httpClient, atLeastOnce())
        .execute(requests.capture(), (HttpClientResponseHandler<Object>) any());
    return requests.getAllValues().stream().map(HttpUriRequestBase::getRequestUri).toList();
  }

  private void runScript() {
    client.executeAction("device-1", "script.ps1", "d2hvYW1p");
  }

  @Test
  @DisplayName("Sends the script without reading the open sessions first")
  void given_script_should_onlySendIt() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, "{\"id\":\"action-1\"}"));

    // Act
    runScript();

    // Assert
    assertThat(requestPaths().subList(1, 2))
        .containsExactly("/api/machines/device-1/runliveresponse");
  }

  @Test
  @DisplayName("Lists the Pending and InProgress Live Response sessions of the device")
  void given_openSessions_should_listThem() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        reply(
            200,
            "{\"value\":[{\"id\":\"action-1\",\"status\":\"InProgress\","
                + "\"requestorComment\":\"OpenAEV payload execution\","
                + "\"creationDateTimeUtc\":\"2020-01-01T00:00:00Z\"}]}"));

    // Act
    List<MdeMachineAction> actions = client.openLiveResponseActions("device-1");

    // Assert
    assertThat(URLDecoder.decode(requestPaths().get(1), StandardCharsets.UTF_8))
        .contains("machineId eq 'device-1'")
        .contains("(status eq 'Pending' or status eq 'InProgress')");
    assertThat(actions)
        .singleElement()
        .satisfies(
            action -> {
              assertThat(action.getStatus()).isEqualTo("InProgress");
              assertThat(action.getRequestorComment()).isEqualTo("OpenAEV payload execution");
            });
  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName("Tells MDE that a stale session is cancelled")
  void given_staleSession_should_sendTheStaleComment() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, "{}"));

    // Act
    client.cancelAction("action-1", MdeExecutorClient.STALE_COMMENT);

    // Assert
    ArgumentCaptor<HttpUriRequestBase> requests = ArgumentCaptor.forClass(HttpUriRequestBase.class);
    verify(httpClient, atLeastOnce())
        .execute(requests.capture(), (HttpClientResponseHandler<Object>) any());
    HttpUriRequestBase cancel = requests.getAllValues().getLast();
    assertThat(cancel.getRequestUri()).isEqualTo("/api/machineactions/action-1/cancel");
    assertThat(EntityUtils.toString(cancel.getEntity())).contains("stale Live Response session");
  }

  @Test
  @DisplayName("Lists no session when MDE gives no value")
  void given_noValue_should_listNoSession() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(200, "{}"));

    // Act & Assert
    assertThat(client.openLiveResponseActions("device-1")).isEmpty();
  }

  @Test
  @DisplayName("Fails the listing of the open sessions when MDE cannot be reached")
  void given_listNetworkError_should_fail() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        invocation -> {
          throw new IOException("MDE unreachable");
        });

    // Act & Assert
    assertThatThrownBy(() -> client.openLiveResponseActions("device-1"))
        .isInstanceOf(ExecutorException.class);
  }

  @Test
  @DisplayName("Fails the cancel of a stale session when MDE cannot be reached")
  void given_staleCancelNetworkError_should_fail() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        invocation -> {
          throw new IOException("MDE unreachable");
        });

    // Act & Assert
    assertThatThrownBy(() -> client.cancelAction("action-1", MdeExecutorClient.STALE_COMMENT))
        .isInstanceOf(ExecutorException.class);
  }

  @Test
  @DisplayName("Cancels an action of the device")
  void given_action_should_cancelIt() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, "{}"));

    // Act
    client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT);

    // Assert
    assertThat(requestPaths()).endsWith("/api/machineactions/action-1/cancel");
  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName("Tells MDE why the action is cancelled")
  void given_action_should_sendTheThresholdComment() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, "{}"));

    // Act
    client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT);

    // Assert
    ArgumentCaptor<HttpUriRequestBase> requests = ArgumentCaptor.forClass(HttpUriRequestBase.class);
    verify(httpClient, atLeastOnce())
        .execute(requests.capture(), (HttpClientResponseHandler<Object>) any());
    HttpUriRequestBase cancel = requests.getAllValues().getLast();
    assertThat(EntityUtils.toString(cancel.getEntity()))
        .contains("OpenAEV: inject execution threshold reached");
  }

  @Test
  @DisplayName("Reports a cancel MDE refuses as a refusal")
  void given_cancelRefused_should_refuse() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(400, "{}"));

    // Act & Assert
    assertRefused(() -> client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT));
  }

  @Test
  @DisplayName("Reports a cancel rejected by a rate limit as a busy EDR")
  void given_cancelRateLimited_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(429, "{}"));

    // Act & Assert
    assertThatThrownBy(() -> client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT))
        .isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Does not call a cancel that cannot reach MDE a refusal")
  void given_cancelNetworkError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        invocation -> {
          throw new IOException("MDE unreachable");
        });

    // Act & Assert
    assertNotRefused(() -> client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT));
  }

  @Test
  @DisplayName("Does not call a cancel that fails on the MDE side a refusal")
  void given_cancelServerError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(503, "{}"));

    // Act & Assert
    assertNotRefused(() -> client.cancelAction("action-1", MdeExecutorClient.THRESHOLD_COMMENT));
  }

  @Test
  @DisplayName("Keeps one HTTP client for every call")
  void given_severalCalls_should_reuseOneHttpClient() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(200, "{\"value\":[],\"Results\":[]}"));

    // Act
    client.devicesAll();
    client.devices("367");
    client.getRecentDeviceActivity(60);

    // Assert
    verify(httpClientFactory, times(1)).httpClientNoRetry(any(Timeout.class), any(Timeout.class));
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {"429|{}", "400|{\"error\":{\"code\":\"ActiveRequestAlreadyExists\"}}"})
  @DisplayName("Treats a rate limit or an open session as a busy device")
  void given_busyDevice_should_beBusy(int code, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(code, body));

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
        reply(403, "{\"error\":{\"code\":\"DisallowedOperation\",\"message\":\"token-123\"}}"));

    // Act & Assert
    assertRefused(this::runScript).contains("DisallowedOperation").doesNotContain("token-123");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"Bad Request", "{\"error\":{\"code\":\"<script>alert(1)</script>\"}}"})
  @DisplayName("Refuses the script with the HTTP status alone when the body has no valid code")
  void given_clientErrorWithoutValidCode_should_refuseWithStatus(String body) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(400, body));

    // Act & Assert
    assertRefused(this::runScript).doesNotContain(body);
  }

  @Test
  @DisplayName("Does not call a server error a refusal")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(503, "{}"));

    // Act & Assert
    assertNotRefused(this::runScript);
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "200|{\"access_token\":\"\"}",
        "200|{\"access_token\":\"token\",\"expires_in\":0}",
        "503|<html>Service Unavailable</html>"
      })
  @DisplayName("Refuses the script when the login fails, since nothing was sent")
  void given_failedLogin_should_refuse(int status, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, body));

    // Act & Assert
    assertRefused(this::runScript);
  }
}

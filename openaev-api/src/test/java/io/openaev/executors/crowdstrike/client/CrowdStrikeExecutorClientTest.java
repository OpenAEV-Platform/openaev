package io.openaev.executors.crowdstrike.client;

import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.ExecutorUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.crowdstrike.CrowdStrikeExecutorIntegration.CROWDSTRIKE_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.crowdstrike.config.CrowdStrikeExecutorConfig;
import io.openaev.executors.exception.ExecutorBusyException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;

class CrowdStrikeExecutorClientTest {

  private static final Answer<Object> AUTHENTICATED = reply(201, "{\"access_token\":\"token\"}");
  private static final Answer<Object> SESSION =
      reply(201, "{\"resources\":[{\"session_id\":\"session-1\"}]}");

  private final CrowdStrikeExecutorConfig config = mock(CrowdStrikeExecutorConfig.class);
  private final HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
  private final CloseableHttpClient httpClient = mock(CloseableHttpClient.class);
  private final CrowdStrikeExecutorClient client =
      new CrowdStrikeExecutorClient(config, httpClientFactory);

  @BeforeEach
  void setUp() {
    when(config.getApiUrl()).thenReturn("https://crowdstrike.example");
    when(config.getClientId()).thenReturn("client-id");
    when(config.getClientSecret()).thenReturn("client-secret");
    when(httpClientFactory.httpClientCustom(any(Timeout.class))).thenReturn(httpClient);
  }

  @Test
  @DisplayName("Logs in, opens a session and sends the command, each within the send timeout")
  void given_acceptedCommand_should_useSendTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, SESSION, reply(201, "{}"));

    // Act
    client.executeAction("device-1", "script", "whoami");

    // Assert
    verify(httpClientFactory, times(3)).httpClientCustom(EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Lists devices within the query timeout")
  void given_devicesListing_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(200, "{}"));

    // Act & Assert
    assertThat(client.devices("group-1")).isEmpty();
    verify(httpClientFactory).httpClientCustom(EDR_QUERY_TIMEOUT);
  }

  @Test
  @DisplayName("Keeps a rate limit on the session as a busy device")
  void given_rateLimitedSession_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(429, ""));

    // Act & Assert
    assertThatThrownBy(() -> client.executeAction("device-1", "script", "whoami"))
        .isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Refuses a session the EDR answers with business errors")
  void given_sessionErrors_should_refuseWithTheirCodes() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        reply(404, "{\"errors\":[{\"code\":404,\"message\":\"device not found\"}]}"));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("device-1", "script", "whoami"),
        CROWDSTRIKE_EXECUTOR_NAME + " refused the call (code 404)");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"{\"resources\":[]}", "{\"resources\":[null]}"})
  @DisplayName("Refuses the command when no session is opened")
  void given_noSession_should_refuse(String sessionReply) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, sessionReply));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("device-1", "script", "whoami"),
        CROWDSTRIKE_EXECUTOR_NAME + " cannot open a session on the device");
  }

  @Test
  @DisplayName("Refuses the command when the login fails, with the error codes once")
  void given_loginErrors_should_refuseWithTheirCodes() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        reply(
            401,
            "{\"errors\":[{\"code\":401,\"message\":\"invalid\"},{\"code\":401,\"message\":\"x\"}]}"));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("device-1", "script", "whoami"),
        CROWDSTRIKE_EXECUTOR_NAME + " authentication failed (code 401)");
  }

  @Test
  @DisplayName("Refuses the command when the login returns no token")
  void given_loginWithoutToken_should_refuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(201, "{}"));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("device-1", "script", "whoami"),
        CROWDSTRIKE_EXECUTOR_NAME + " authentication failed");
  }
}

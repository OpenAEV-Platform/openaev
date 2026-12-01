package io.openaev.executors.paloaltocortex.client;

import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.ExecutorUtils.EDR_CONNECT_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.paloaltocortex.PaloAltoCortexExecutorIntegration.PALOALTOCORTEX_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.paloaltocortex.config.PaloAltoCortexExecutorConfig;
import io.openaev.utils.helpers.MockCloudServer;
import io.openaev.utils.helpers.TlsTestSupport;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaloAltoCortexExecutorClientTest {

  private final PaloAltoCortexExecutorConfig config = mock(PaloAltoCortexExecutorConfig.class);
  private final HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
  private final CloseableHttpClient httpClient = mock(CloseableHttpClient.class);
  private final PaloAltoCortexExecutorClient client =
      new PaloAltoCortexExecutorClient(config, httpClientFactory);

  @BeforeEach
  void setUp() {
    when(config.getApiUrl()).thenReturn("https://cortex.example/public_api/v1/");
    when(config.getApiKeyId()).thenReturn("1");
    when(config.getApiKey()).thenReturn("api-key");
    givenEdrHttpClient(httpClientFactory, httpClient);
  }

  @Test
  @DisplayName("Runs a script within the send timeout")
  void given_acceptedScript_should_useSendTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"reply\":{\"action_id\":1}}"));

    // Act
    client.executeScript("endpoint-1", "script-1", "whoami");

    // Assert
    verify(httpClientFactory).httpClientNoRetry(EDR_CONNECT_TIMEOUT, EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Lists endpoints within the query timeout")
  void given_endpointsListing_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"reply\":{\"total_count\":0,\"endpoints\":[]}}"));

    // Act & Assert
    assertThat(client.endpoints("group-1")).isEmpty();
    verify(httpClientFactory).httpClientNoRetry(EDR_CONNECT_TIMEOUT, EDR_QUERY_TIMEOUT);
  }

  @Test
  @DisplayName("Treats a rate limit as a busy device")
  void given_rateLimit_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(429, ""));

    // Act & Assert
    assertThatThrownBy(() -> client.executeScript("endpoint-1", "script-1", "whoami"))
        .isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Refuses a script on a client error")
  void given_clientError_should_refuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(403, "{}"));

    // Act & Assert
    assertRefused(
        () -> client.executeScript("endpoint-1", "script-1", "whoami"),
        PALOALTOCORTEX_EXECUTOR_NAME + " refused the call (HTTP 403)");
  }

  @Test
  @DisplayName("Refuses a script the EDR answers with an error code")
  void given_errorCode_should_refuse() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        reply(200, "{\"reply\":{\"err_code\":400,\"err_msg\":\"failed\",\"err_extra\":\"x\"}}"));

    // Act & Assert
    assertRefused(
        () -> client.executeScript("endpoint-1", "script-1", "whoami"),
        PALOALTOCORTEX_EXECUTOR_NAME + " refused the script (code 400)");
  }

  @Test
  @DisplayName("Does not call a server error a refusal, even with an error code")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "{\"reply\":{\"err_code\":500,\"err_msg\":\"x\"}}"));

    // Act & Assert
    assertNotRefused(() -> client.executeScript("endpoint-1", "script-1", "whoami"));
  }

  @Nested
  @DisplayName("Against a real HTTP server")
  class RealServer {

    private MockCloudServer server;
    private PaloAltoCortexExecutorClient realClient;

    @BeforeEach
    void startServer() throws Exception {
      server = MockCloudServer.start();
      PaloAltoCortexExecutorConfig serverConfig = mock(PaloAltoCortexExecutorConfig.class);
      when(serverConfig.getApiUrl()).thenReturn(server.url("/public_api/v1/"));
      when(serverConfig.getApiKeyId()).thenReturn("1");
      when(serverConfig.getApiKey()).thenReturn("api-key");
      realClient =
          new PaloAltoCortexExecutorClient(
              serverConfig, new HttpClientFactory(TlsTestSupport.jdkTrustManager()));
    }

    @AfterEach
    void stopServer() {
      server.close();
    }

    @ParameterizedTest(name = "HTTP {0}")
    @ValueSource(ints = {429, 503})
    @DisplayName("Never sends a script twice")
    void given_rateLimitOrUnavailable_should_sendOnce(int status) {
      // Arrange
      server.respond("/public_api/v1/scripts/run_script", status, "application/json", "{}");

      // Act & Assert
      assertThatThrownBy(() -> realClient.executeScript("endpoint-1", "script-1", "whoami"))
          .isInstanceOf(ExecutorException.class);
      assertThat(server.requests()).hasSize(1);
    }
  }
}

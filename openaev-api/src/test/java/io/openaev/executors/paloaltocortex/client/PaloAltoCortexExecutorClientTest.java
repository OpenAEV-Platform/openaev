package io.openaev.executors.paloaltocortex.client;

import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.ExecutorUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.paloaltocortex.PaloAltoCortexExecutorIntegration.PALOALTOCORTEX_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.paloaltocortex.config.PaloAltoCortexExecutorConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
    when(httpClientFactory.httpClientCustom(any(Timeout.class))).thenReturn(httpClient);
  }

  @Test
  @DisplayName("Runs a script within the send timeout")
  void given_acceptedScript_should_useSendTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"reply\":{\"action_id\":1}}"));

    // Act
    client.executeScript("endpoint-1", "script-1", "whoami");

    // Assert
    verify(httpClientFactory).httpClientCustom(EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Lists endpoints within the query timeout")
  void given_endpointsListing_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"reply\":{\"total_count\":0,\"endpoints\":[]}}"));

    // Act & Assert
    assertThat(client.endpoints("group-1")).isEmpty();
    verify(httpClientFactory).httpClientCustom(EDR_QUERY_TIMEOUT);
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
        reply(200, "{\"reply\":{\"err_code\":500,\"err_msg\":\"failed\",\"err_extra\":\"x\"}}"));

    // Act & Assert
    assertRefused(
        () -> client.executeScript("endpoint-1", "script-1", "whoami"),
        PALOALTOCORTEX_EXECUTOR_NAME + " refused the script (code 500)");
  }

  @Test
  @DisplayName("Leaves the agent pending on a server error")
  void given_serverError_should_notFail() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "{}"));

    // Act & Assert
    assertThatCode(() -> client.executeScript("endpoint-1", "script-1", "whoami"))
        .doesNotThrowAnyException();
  }
}

package io.openaev.executors.tanium.client;

import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.ExecutorUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.tanium.TaniumExecutorIntegration.TANIUM_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.tanium.config.TaniumExecutorConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TaniumExecutorClientTest {

  private final TaniumExecutorConfig config = mock(TaniumExecutorConfig.class);
  private final HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
  private final CloseableHttpClient httpClient = mock(CloseableHttpClient.class);
  private final TaniumExecutorClient client = new TaniumExecutorClient(config, httpClientFactory);

  @BeforeEach
  void setUp() {
    when(config.getGatewayUrl()).thenReturn("https://tanium.example/graphql");
    when(config.getApiKey()).thenReturn("api-key");
    when(config.getActionGroupId()).thenReturn(4);
    when(httpClientFactory.httpClientCustom(any(Timeout.class))).thenReturn(httpClient);
  }

  @Test
  @DisplayName("Sends an action within the send timeout")
  void given_acceptedAction_should_useSendTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":{}}"));

    // Act
    client.executeAction("endpoint-1", 42, "whoami");

    // Assert
    verify(httpClientFactory).httpClientCustom(EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Reads a computer group within the query timeout")
  void given_computerGroupQuery_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":{}}"));

    // Act
    client.computerGroup("1");

    // Assert
    verify(httpClientFactory).httpClientCustom(EDR_QUERY_TIMEOUT);
  }

  @Test
  @DisplayName("Treats a rate limit as a busy device")
  void given_rateLimit_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(429, ""));

    // Act & Assert
    assertThatThrownBy(() -> client.executeAction("endpoint-1", 42, "whoami"))
        .isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Refuses an action with GraphQL errors, without echoing them")
  void given_graphQlErrors_should_refuse() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        reply(200, "{\"errors\":[{\"message\":\"bad params token-123\"}],\"data\":null}"));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("endpoint-1", 42, "whoami"),
        TANIUM_EXECUTOR_NAME + " refused the action (GraphQL errors)");
  }

  @Test
  @DisplayName("Refuses an action on a client error")
  void given_clientError_should_refuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(403, "forbidden"));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("endpoint-1", 42, "whoami"),
        TANIUM_EXECUTOR_NAME + " refused the call (HTTP 403)");
  }

  @Test
  @DisplayName("Does not call a server error a refusal")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "unavailable"));

    // Act & Assert
    assertThatThrownBy(() -> client.executeAction("endpoint-1", 42, "whoami"))
        .isInstanceOf(ExecutorException.class)
        .isNotInstanceOf(ExecutorRefusedException.class);
  }
}

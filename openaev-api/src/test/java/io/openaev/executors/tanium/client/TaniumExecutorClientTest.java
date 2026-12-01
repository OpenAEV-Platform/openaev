package io.openaev.executors.tanium.client;

import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.executors.utils.ExecutorUtils.EDR_CONNECT_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_QUERY_TIMEOUT;
import static io.openaev.executors.utils.ExecutorUtils.EDR_SEND_TIMEOUT;
import static io.openaev.integration.impl.executors.tanium.TaniumExecutorIntegration.TANIUM_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.tanium.config.TaniumExecutorConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
    givenEdrHttpClient(httpClientFactory, httpClient);
  }

  @Test
  @DisplayName("Sends an action within the send timeout")
  void given_acceptedAction_should_useSendTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":{}}"));

    // Act
    client.executeAction("endpoint-1", 42, "whoami");

    // Assert
    verify(httpClientFactory).httpClientNoRetry(EDR_CONNECT_TIMEOUT, EDR_SEND_TIMEOUT);
  }

  @Test
  @DisplayName("Reads a computer group within the query timeout")
  void given_computerGroupQuery_should_useQueryTimeout() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":{}}"));

    // Act
    client.computerGroup("1");

    // Assert
    verify(httpClientFactory).httpClientNoRetry(EDR_CONNECT_TIMEOUT, EDR_QUERY_TIMEOUT);
  }

  @Test
  @DisplayName("Fails a listing answered with GraphQL errors")
  void given_listingWithErrors_should_fail() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"errors\":[{\"message\":\"denied\"}],\"data\":null}"));

    // Act & Assert
    assertThatThrownBy(() -> client.endpoints("1"))
        .isInstanceOf(ExecutorException.class)
        .hasMessageContaining("denied");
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

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "{\"errors\":[{\"message\":\"bad params token-123\"}],\"data\":{\"actionCreate\":null}}",
        "{\"errors\":[{\"message\":\"x\"}],\"data\":{\"actionCreate\":{\"action\":null}}}"
      })
  @DisplayName("Refuses an action the EDR did not create, without echoing the errors")
  void given_graphQlErrorsWithoutAction_should_refuse(String answer) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, answer));

    // Act & Assert
    assertRefused(
        () -> client.executeAction("endpoint-1", 42, "whoami"),
        TANIUM_EXECUTOR_NAME + " refused the action (GraphQL errors)");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "{\"errors\":[],\"data\":{}}",
        "{\"errors\":[{\"message\":\"warning\"}],\"data\":{\"actionCreate\":{\"action\":{\"id\":\"1\"}}}}"
      })
  @DisplayName("Keeps an action the EDR created, even with GraphQL errors")
  void given_createdAction_should_notRefuse(String answer) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, answer));

    // Act & Assert
    assertThatCode(() -> client.executeAction("endpoint-1", 42, "whoami"))
        .doesNotThrowAnyException();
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
    assertNotRefused(() -> client.executeAction("endpoint-1", 42, "whoami"));
  }
}

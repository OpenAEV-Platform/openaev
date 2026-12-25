package io.openaev.executors.tanium.client;

import static io.openaev.executors.EdrClientTestHelper.NOT_JSON_PARSE_ERROR;
import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.architecture.JsonReferenceFiles;
import io.openaev.architecture.SentRequests;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.tanium.config.TaniumExecutorConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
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
    assertRefused(() -> client.executeAction("endpoint-1", 42, "whoami"))
        .doesNotContain("token-123");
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
    assertRefused(() -> client.executeAction("endpoint-1", 42, "whoami"));
  }

  @Test
  @DisplayName("Does not call a server error a refusal")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "unavailable"));

    // Act & Assert
    assertNotRefused(() -> client.executeAction("endpoint-1", 42, "whoami"));
  }

  @Nested
  @DisplayName("JSON exchanged with the EDR")
  class JsonExchange {

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the action without calling it a refusal when its reply is not JSON")
    void given_malformedActionReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.executeAction("endpoint-1", 42, "whoami"))
          .hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName(
        "Fails the endpoint listing without calling it a refusal when its reply is not JSON")
    void given_malformedEndpointsReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.endpoints("1")).hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the computer group without calling it a refusal when its reply is not JSON")
    void given_malformedComputerGroupReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.computerGroup("1")).hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_026")
    @DisplayName("Sends the reference request body for an action")
    void given_action_should_sendReferenceBody() throws Exception {
      // Arrange
      givenReplies(
          httpClient, reply(200, "{\"data\":{\"actionCreate\":{\"action\":{\"id\":\"1\"}}}}"));

      // Act
      assertThatCode(() -> client.executeAction("endpoint-1", 42, "echo \"C:\\temp\""))
          .doesNotThrowAnyException();

      // Assert
      JsonReferenceFiles.assertSameJson(
          "executors/tanium-execute-action.json", SentRequests.capturedFrom(httpClient));
    }
  }
}

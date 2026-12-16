package io.openaev.executors.crowdstrike.client;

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
import io.openaev.executors.crowdstrike.config.CrowdStrikeExecutorConfig;
import io.openaev.executors.exception.ExecutorBusyException;
import org.apache.hc.client5.http.ClientProtocolException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    givenEdrHttpClient(httpClientFactory, httpClient);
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

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "404|{\"errors\":[{\"code\":404,\"message\":\"device not found\"}]}",
        "403|<html>Forbidden</html>",
        "200|{\"errors\":[{\"code\":40401,\"message\":\"x\"}]}"
      })
  @DisplayName("Refuses a session the EDR refuses")
  void given_refusedSession_should_refuse(int status, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(status, body));

    // Act & Assert
    assertRefused(() -> client.executeAction("device-1", "script", "whoami"));
  }

  @Test
  @DisplayName("Does not call a server error on the command a refusal")
  void given_serverErrorOnCommand_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        AUTHENTICATED,
        SESSION,
        reply(500, "{\"errors\":[{\"code\":500,\"message\":\"internal error\"}]}"));

    // Act & Assert
    assertNotRefused(() -> client.executeAction("device-1", "script", "whoami"));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"{\"resources\":[]}", "{\"resources\":[null]}"})
  @DisplayName("Refuses the command when no session is opened")
  void given_noSession_should_refuse(String sessionReply) throws Exception {
    // Arrange
    givenReplies(httpClient, AUTHENTICATED, reply(201, sessionReply));

    // Act & Assert
    assertRefused(() -> client.executeAction("device-1", "script", "whoami"));
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "401|{\"errors\":[{\"code\":401,\"message\":\"invalid\"}]}",
        "503|<html>Service Unavailable</html>",
        "200|{\"errors\":[{\"code\":401,\"message\":\"a\"},{\"code\":401,\"message\":\"b\"}]}",
        "201|{}"
      })
  @DisplayName("Refuses the command when the login fails, since nothing was sent")
  void given_failedLogin_should_refuse(int status, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, body));

    // Act & Assert
    assertRefused(() -> client.executeAction("device-1", "script", "whoami"));
  }

  @Nested
  @DisplayName("JSON exchanged with the EDR (RFC-OAEV-0002)")
  class JsonExchange {

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the command without calling it a refusal when its reply is not JSON")
    void given_malformedCommandReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, AUTHENTICATED, SESSION, reply(201, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.executeAction("device-1", "script", "whoami"))
          .isInstanceOf(ClientProtocolException.class)
          .hasMessageContaining("/real-time-response/entities/active-responder-command/v1");
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Refuses the command when the login reply is not JSON")
    void given_malformedLoginReply_should_refuse() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(201, "not json {"));

      // Act & Assert
      assertRefused(() -> client.executeAction("device-1", "script", "whoami"));
    }

    @Test
    @Tag("rfc_oaev_0002_tst_026")
    @DisplayName("Sends the reference request bodies for a command")
    void given_command_should_sendReferenceBodies() throws Exception {
      // Arrange
      givenReplies(httpClient, AUTHENTICATED, SESSION, reply(201, "{}"));

      // Act
      assertThatCode(() -> client.executeAction("device-1", "script", "whoami"))
          .doesNotThrowAnyException();

      // Assert
      JsonReferenceFiles.assertSameJson(
          "executors/crowdstrike-execute-action.json", SentRequests.capturedFrom(httpClient));
    }
  }
}

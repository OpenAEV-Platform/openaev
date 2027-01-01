package io.openaev.executors.paloaltocortex.client;

import static io.openaev.executors.EdrClientTestHelper.NOT_JSON_PARSE_ERROR;
import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.architecture.JsonReferenceFiles;
import io.openaev.architecture.SentRequests;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.paloaltocortex.config.PaloAltoCortexExecutorConfig;
import io.openaev.executors.paloaltocortex.model.PaloAltoCortexCommandList;
import io.openaev.utils.helpers.MockCloudServer;
import io.openaev.utils.helpers.TlsTestSupport;
import java.util.List;
import org.apache.hc.client5.http.ClientProtocolException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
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
    assertRefused(() -> client.executeScript("endpoint-1", "script-1", "whoami"));
  }

  @Test
  @DisplayName("Refuses a script the EDR answers with an error code")
  void given_errorCode_should_refuse() throws Exception {
    // Arrange
    givenReplies(
        httpClient,
        reply(200, "{\"reply\":{\"err_code\":400,\"err_msg\":\"failed\",\"err_extra\":\"x\"}}"));

    // Act & Assert
    assertRefused(() -> client.executeScript("endpoint-1", "script-1", "whoami"));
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

  @Nested
  @DisplayName("JSON exchanged with the EDR")
  class JsonExchange {

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the script without calling it a refusal when its reply is not JSON")
    void given_malformedScriptReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.executeScript("endpoint-1", "script-1", "whoami"))
          .hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the script without calling it a refusal when its body cannot be written")
    void given_unwritableCommand_should_failWithoutRefusing() throws Exception {
      // Arrange
      Object command = new UnwritableCommand();

      // Act & Assert
      assertNotRefused(() -> client.executeScript("endpoint-1", "script-1", command))
          .isInstanceOf(ClientProtocolException.class);
      verify(httpClient, never())
          .execute(any(ClassicHttpRequest.class), any(HttpClientResponseHandler.class));
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName(
        "Fails the endpoint listing without calling it a refusal when its reply is not JSON")
    void given_malformedEndpointsReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.endpoints("group-1"))
          .hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_026")
    @DisplayName("Sends the reference request body for a script")
    void given_script_should_sendReferenceBody() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "{\"reply\":{\"action_id\":1,\"status\":1}}"));
      PaloAltoCortexCommandList command = new PaloAltoCortexCommandList();
      command.setCommands_list(List.of("powershell.exe -EncodedCommand d2hvYW1p"));

      // Act
      assertThatCode(() -> client.executeScript("endpoint-1", "script-1", command))
          .doesNotThrowAnyException();

      // Assert
      JsonReferenceFiles.assertSameJson(
          "executors/paloaltocortex-execute-script.json", SentRequests.capturedFrom(httpClient));
    }
  }

  // Jackson cannot write it: its only property fails to read.
  static class UnwritableCommand {

    public String getValue() {
      throw new IllegalStateException("unwritable");
    }
  }
}

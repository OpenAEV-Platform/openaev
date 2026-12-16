package io.openaev.executors.sentinelone.client;

import static io.openaev.executors.EdrClientTestHelper.NOT_JSON_PARSE_ERROR;
import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.openaev.architecture.JsonReferenceFiles;
import io.openaev.architecture.SentRequests;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.model.SentinelOneAgent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
// The script tests never list agents, so they leave the filter stubs unused.
@MockitoSettings(strictness = Strictness.LENIENT)
class SentinelOneExecutorClientTest {

  @Mock private SentinelOneExecutorConfig config;
  @Mock private HttpClientFactory httpClientFactory;
  @Mock private CloseableHttpClient httpClient;

  private SentinelOneExecutorClient client;

  @BeforeEach
  void setUp() throws Exception {
    when(config.getApiUrl()).thenReturn("https://example.sentinelone/");
    when(config.getApiKey()).thenReturn("api-key");
    when(config.getAccountId()).thenReturn("account-1");
    when(config.getSiteId()).thenReturn(null);
    when(config.getGroupId()).thenReturn(null);
    givenEdrHttpClient(httpClientFactory, httpClient);
    client = new SentinelOneExecutorClient(config, httpClientFactory);
  }

  @Test
  void given_responseWithoutPagination_should_collectAgentsWithoutFailing() throws Exception {
    when(httpClient.execute(any(HttpGet.class), anyResponseHandler()))
        .thenReturn("{\"data\":[{\"uuid\":\"agent-1\"}]}");

    Set<SentinelOneAgent> agents = client.agents();

    assertEquals(1, agents.size());
    assertEquals("agent-1", agents.iterator().next().getUuid());
    verify(httpClient, times(1)).execute(any(HttpGet.class), anyResponseHandler());
  }

  @Test
  void given_multiplePages_should_requestEachPageWithSingleCursorParam() throws Exception {
    List<String> requestedUris = new ArrayList<>();
    AtomicInteger callIndex = new AtomicInteger();
    when(httpClient.execute(any(HttpGet.class), anyResponseHandler()))
        .thenAnswer(
            invocation -> {
              HttpGet request = invocation.getArgument(0);
              requestedUris.add(request.getUri().toString());
              if (callIndex.getAndIncrement() == 0) {
                return "{\"data\":[{\"uuid\":\"agent-1\"}],\"pagination\":{\"nextCursor\":\"cursor-1\"}}";
              }
              return "{\"data\":[{\"uuid\":\"agent-2\"}],\"pagination\":{\"nextCursor\":null}}";
            });

    Set<SentinelOneAgent> agents = client.agents();

    assertEquals(2, agents.size());
    assertEquals(2, requestedUris.size());
    assertTrue(requestedUris.get(0).endsWith("agents?isActive=true&accountIds=account-1"));
    assertTrue(
        requestedUris.get(1).endsWith("agents?isActive=true&accountIds=account-1&cursor=cursor-1"));
    assertEquals(0, countOccurrences(requestedUris.get(0), "&cursor="));
    assertEquals(1, countOccurrences(requestedUris.get(1), "&cursor="));
  }

  @Test
  void given_repeatedCursor_should_stopAfterCursorAlreadyVisited() throws Exception {
    AtomicInteger callIndex = new AtomicInteger();
    when(httpClient.execute(any(HttpGet.class), anyResponseHandler()))
        .thenAnswer(
            invocation -> {
              if (callIndex.getAndIncrement() == 0) {
                return "{\"data\":[{\"uuid\":\"agent-1\"}],\"pagination\":{\"nextCursor\":\"cursor-repeat\"}}";
              }
              return "{\"data\":[{\"uuid\":\"agent-2\"}],\"pagination\":{\"nextCursor\":\"cursor-repeat\"}}";
            });

    Set<SentinelOneAgent> agents = client.agents();

    assertEquals(2, agents.size());
    verify(httpClient, times(2)).execute(any(HttpGet.class), anyResponseHandler());
  }

  @Test
  @DisplayName("Skips a listing the EDR answers with errors")
  void given_listingErrors_should_returnNoAgent() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"errors\":[{\"code\":4010010,\"title\":\"x\"}]}"));

    // Act & Assert
    assertTrue(client.agents().isEmpty());
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "400|{\"errors\":[{\"code\":4000010,\"detail\":\"token-123\"}]}",
        "403|<html>Forbidden</html>",
        "200|{\"errors\":[{\"code\":4000010,\"detail\":\"token-123\"}]}"
      })
  @DisplayName("Refuses a script the EDR refuses, never with its message")
  void given_refusedScript_should_refuse(int status, String body) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, body));

    // Act & Assert
    assertRefused(() -> client.executeScript("agent-1", "script-1", "whoami"))
        .doesNotContain("token-123");
  }

  @Test
  @DisplayName("Does not call a server error a refusal, even with an error body")
  void given_serverError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "{\"errors\":[{\"code\":5000000,\"title\":\"x\"}]}"));

    // Act & Assert
    assertNotRefused(() -> client.executeScript("agent-1", "script-1", "whoami"));
  }

  @Test
  @DisplayName("Refuses a script when the API key is rejected")
  void given_rejectedApiKey_should_refuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(401, "{}"));

    // Act & Assert
    assertRefused(() -> client.executeScript("agent-1", "script-1", "whoami"));
  }

  @Test
  @DisplayName("Treats a rate limit as a busy device")
  void given_rateLimit_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(429, ""));

    // Act & Assert
    assertThatThrownBy(() -> client.executeScript("agent-1", "script-1", "whoami"))
        .isInstanceOf(ExecutorBusyException.class);
  }

  @Test
  @DisplayName("Returns the task SentinelOne opened for the script")
  void given_acceptedScript_should_returnTaskId() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":{\"parentTaskId\":\"task-1\"}}"));

    // Act & Assert
    assertEquals(Optional.of("task-1"), client.executeScript("agent-1", "script-1", "whoami"));
  }

  @Test
  @DisplayName("Reads the status of a script task")
  void given_knownTask_should_returnStatus() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":[{\"status\":\"completed\"}]}"));

    // Act & Assert
    assertEquals(Optional.of("completed"), client.scriptStatus("task-1"));
  }

  @Test
  @DisplayName("Returns no status for a task SentinelOne does not know")
  void given_unknownTask_should_returnNoStatus() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "{\"data\":[]}"));

    // Act & Assert
    assertEquals(Optional.empty(), client.scriptStatus("task-1"));
  }

  @Test
  @DisplayName("Does not call an unreadable status a refusal")
  void given_unreadableStatus_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(200, "not json"));

    // Act & Assert
    assertNotRefused(() -> client.scriptStatus("task-1"));
  }

  @ParameterizedTest(name = "HTTP {0}")
  @CsvSource({"401", "403"})
  @DisplayName("Refuses a status the API key may not read")
  void given_deniedStatus_should_refuse(int status) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, "{}"));

    // Act & Assert
    assertRefused(() -> client.scriptStatus("task-1"));
  }

  @Test
  @DisplayName("Does not call a server error on a status a refusal")
  void given_statusServerError_should_notRefuse() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(503, "{}"));

    // Act & Assert
    assertNotRefused(() -> client.scriptStatus("task-1"));
  }

  @Test
  @DisplayName("Treats a rate limit on a status as a busy device")
  void given_statusRateLimit_should_beBusy() throws Exception {
    // Arrange
    givenReplies(httpClient, reply(429, ""));

    // Act & Assert
    assertThatThrownBy(() -> client.scriptStatus("task-1"))
        .isInstanceOf(ExecutorBusyException.class);
  }

  private static int countOccurrences(String input, String token) {
    int count = 0;
    int position = 0;
    while ((position = input.indexOf(token, position)) != -1) {
      count++;
      position += token.length();
    }
    return count;
  }

  @SuppressWarnings("unchecked")
  private static HttpClientResponseHandler<String> anyResponseHandler() {
    return (HttpClientResponseHandler<String>) any(HttpClientResponseHandler.class);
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
      assertNotRefused(() -> client.executeScript("agent-1", "script-1", "whoami"))
          .hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails the status without calling it a refusal when its reply is not JSON")
    void given_malformedStatusReply_should_failWithoutRefusing() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertNotRefused(() -> client.scriptStatus("task-1"))
          .hasMessageContaining(NOT_JSON_PARSE_ERROR);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_026")
    @DisplayName("Sends the reference request body for a script")
    void given_script_should_sendReferenceBody() throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "{\"data\":{\"parentTaskId\":\"task-1\"}}"));

      // Act
      assertThatCode(() -> client.executeScript("agent-1", "script-1", "whoami"))
          .doesNotThrowAnyException();

      // Assert
      JsonReferenceFiles.assertSameJson(
          "executors/sentinelone-execute-script.json", SentRequests.capturedFrom(httpClient));
    }
  }
}

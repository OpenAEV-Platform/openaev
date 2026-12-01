package io.openaev.executors.sentinelone.client;

import static io.openaev.executors.EdrClientTestHelper.assertNotRefused;
import static io.openaev.executors.EdrClientTestHelper.assertRefused;
import static io.openaev.executors.EdrClientTestHelper.givenEdrHttpClient;
import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static io.openaev.integration.impl.executors.sentinelone.SentinelOneExecutorIntegration.SENTINELONE_EXECUTOR_NAME;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.model.SentinelOneAgent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
        "400|{\"errors\":[{\"code\":4000010,\"detail\":\"token-123\"}]}|refused the call (HTTP 400)",
        "403|<html>Forbidden</html>|refused the call (HTTP 403)",
        "200|{\"errors\":[{\"code\":4000010,\"detail\":\"token-123\"}]}|refused the script (code 4000010)"
      })
  @DisplayName("Refuses a script the EDR refuses, never with its message")
  void given_refusedScript_should_refuse(int status, String body, String reason) throws Exception {
    // Arrange
    givenReplies(httpClient, reply(status, body));

    // Act & Assert
    assertRefused(
        () -> client.executeScript("agent-1", "script-1", "whoami"),
        SENTINELONE_EXECUTOR_NAME + " " + reason);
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
    assertRefused(
        () -> client.executeScript("agent-1", "script-1", "whoami"),
        SENTINELONE_EXECUTOR_NAME + " authentication failed (HTTP 401)");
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
}

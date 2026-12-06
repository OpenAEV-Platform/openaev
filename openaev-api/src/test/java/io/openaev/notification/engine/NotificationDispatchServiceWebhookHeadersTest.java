package io.openaev.notification.engine;

import static io.openaev.notification.engine.WebhookTestFixture.DIRECT;
import static io.openaev.notification.engine.WebhookTestFixture.HOST;
import static io.openaev.notification.engine.WebhookTestFixture.loopback4;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Webhook notifier request (verbs, headers and URL)")
class NotificationDispatchServiceWebhookHeadersTest {

  private record Received(
      String method,
      String requestUri,
      String host,
      List<String> contentTypes,
      String contentLength,
      String acceptEncoding,
      String custom,
      String body) {}

  private final WebhookTestFixture fixture = new WebhookTestFixture();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private int port;

  @BeforeEach
  void startServer() throws Exception {
    port =
        fixture
            .serve(
                loopback4(),
                0,
                exchange -> {
                  var headers = exchange.getRequestHeaders();
                  received.add(
                      new Received(
                          exchange.getRequestMethod(),
                          exchange.getRequestURI().toString(),
                          headers.getFirst("Host"),
                          headers.get("Content-Type"),
                          headers.getFirst("Content-Length"),
                          headers.getFirst("Accept-Encoding"),
                          headers.getFirst("X-Custom"),
                          new String(
                              exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                  exchange.sendResponseHeaders(200, -1);
                  exchange.close();
                })
            .getAddress()
            .getPort();
  }

  @AfterEach
  void stopServer() throws Exception {
    fixture.close();
  }

  private void dispatch(Map<String, Object> configuration) {
    WebhookTestFixture.dispatch(
        fixture.service(new WebhookTargetValidator(true), fixture.toLoopback(), DIRECT),
        configuration);
  }

  private String url() {
    return "http://" + HOST + ":" + port + "/hook";
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE", "GET"})
  void given_allowed_verb_should_deliver_json_with_headers_and_one_lookup(String verb) {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "verb", verb, "headers", Map.of("X-Custom", "value"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(1, received.size());
    Received request = received.get(0);
    assertEquals(verb, request.method());
    assertEquals("/hook", request.requestUri());
    assertEquals(HOST + ":" + port, request.host());
    assertEquals(List.of("application/json"), request.contentTypes());
    assertEquals("value", request.custom());
    assertTrue(request.body().contains("\"notification_name\":\"trigger\""));
    assertEquals(
        String.valueOf(request.body().getBytes(StandardCharsets.UTF_8).length),
        request.contentLength());
    assertNull(request.acceptEncoding());
    assertEquals(1, fixture.lookups.get());
  }

  @Test
  void given_content_type_header_should_send_it_once() {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "headers", Map.of("Content-Type", "text/plain"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(1, received.size());
    assertEquals(List.of("text/plain"), received.get(0).contentTypes());
  }

  @Test
  void given_url_with_user_info_should_send_host_without_credentials() {
    // Arrange
    String withUserInfo = "http://user:secret@" + HOST + ":" + port + "/hook?a=b";

    // Act
    dispatch(Map.of("url", withUserInfo));

    // Assert
    assertEquals(1, received.size());
    Received request = received.get(0);
    assertEquals(HOST + ":" + port, request.host());
    assertEquals("/hook?a=b", request.requestUri());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"Host", "Connection", "Upgrade", "Expect"})
  void given_restricted_header_should_not_send_the_request(String name) {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "headers", Map.of(name, "other.example.com"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(0, received.size());
    assertEquals(0, fixture.lookups.get()); // refused before any connection is made
  }

  // The client refuses this header itself, so no block of the service is guarded by this case.
  @Test
  void given_content_length_header_should_not_send_the_request() {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "headers", Map.of("Content-Length", "5"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(0, received.size());
  }

  @Test
  void given_header_name_that_is_not_a_token_should_not_send_the_request() {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "headers", Map.of("X-Custom\r\nX-Other", "value"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(0, received.size());
    assertEquals(0, fixture.lookups.get()); // refused before any connection is made
  }

  @Test
  void given_header_value_with_a_line_break_should_not_send_the_request() {
    // Arrange
    Map<String, Object> configuration =
        Map.of("url", url(), "headers", Map.of("X-Custom", "a\r\nX-Other: b"));

    // Act
    dispatch(configuration);

    // Assert
    assertEquals(0, received.size());
    assertEquals(0, fixture.lookups.get()); // refused before any connection is made
  }
}

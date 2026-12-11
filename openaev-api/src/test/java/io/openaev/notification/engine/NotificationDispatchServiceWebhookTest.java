package io.openaev.notification.engine;

import static io.openaev.notification.engine.WebhookTestFixture.DIRECT;
import static io.openaev.notification.engine.WebhookTestFixture.HOST;
import static io.openaev.notification.engine.WebhookTestFixture.address;
import static io.openaev.notification.engine.WebhookTestFixture.dispatch;
import static io.openaev.notification.engine.WebhookTestFixture.keysFor;
import static io.openaev.notification.engine.WebhookTestFixture.loopback4;
import static io.openaev.notification.engine.WebhookTestFixture.selecting;
import static io.openaev.notification.engine.WebhookTestFixture.tls;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.openaev.security.ssrf.HostResolver;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

@DisplayName("Webhook notifier delivery (one guarded lookup per connection)")
class NotificationDispatchServiceWebhookTest {

  private record Received(String path, String cookie) {}

  private final WebhookTestFixture fixture = new WebhookTestFixture();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final List<String> viaProxy = new CopyOnWriteArrayList<>();
  private final CountDownLatch release = new CountDownLatch(1);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private HttpServer proxy;
  private int port;
  private volatile int status = 200;

  @BeforeEach
  void startServers() throws Exception {
    port = fixture.serve(loopback4(), 0, this::answer).getAddress().getPort();
    proxy =
        fixture.serve(
            InetAddress.getLoopbackAddress(),
            0,
            exchange -> {
              viaProxy.add(exchange.getRequestURI().toString());
              exchange.getRequestBody().readAllBytes();
              exchange.sendResponseHeaders(200, -1);
              exchange.close();
            });
    logs.start();
    ((Logger) LoggerFactory.getLogger(NotificationDispatchService.class)).addAppender(logs);
  }

  @AfterEach
  void stopServers() throws Exception {
    ((Logger) LoggerFactory.getLogger(NotificationDispatchService.class)).detachAppender(logs);
    release.countDown();
    fixture.close();
  }

  private void answer(HttpExchange exchange) throws IOException {
    if (exchange.getRequestURI().getPath().equals("/slow")) {
      slowBody(exchange);
      return;
    }
    received.add(
        new Received(
            exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Cookie")));
    exchange.getRequestBody().readAllBytes();
    exchange.getResponseHeaders().add("Set-Cookie", "session=1");
    if (status >= 300 && status < 400) {
      exchange.getResponseHeaders().add("Location", "/elsewhere");
    }
    exchange.sendResponseHeaders(status, -1);
    exchange.close();
  }

  // Answers the headers and one byte of a long body, then waits: the call must not wait for it.
  private void slowBody(HttpExchange exchange) throws IOException {
    exchange.getRequestBody().readAllBytes();
    exchange.sendResponseHeaders(200, 1000);
    exchange.getResponseBody().write(1);
    exchange.getResponseBody().flush();
    await(release, 20);
    exchange.close();
  }

  private static void await(CountDownLatch latch, int seconds) {
    try {
      latch.await(seconds, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private DnsResolver publicHost() throws Exception {
    return fixture.guarded(address(HOST, 93, 184, 216, 34));
  }

  private Proxy localProxy() {
    return new Proxy(
        Proxy.Type.HTTP,
        InetSocketAddress.createUnresolved("127.0.0.1", proxy.getAddress().getPort()));
  }

  /** Internal targets allowed on the validator only: the connection guard is what is exercised. */
  private void dispatchThrough(DnsResolver resolver, Map<String, Object> configuration) {
    dispatch(fixture.service(new WebhookTargetValidator(true), resolver, DIRECT), configuration);
  }

  /** The production wiring (real lookup, real proxy selection) with the given setting. */
  private NotificationDispatchService productionService(boolean allowInternalTargets) {
    // The setting seen by the connection, while the early URL check lets the target through.
    return fixture.service(
        new WebhookTargetValidator(true) {
          @Override
          public boolean allowsInternalTargets() {
            return allowInternalTargets;
          }
        },
        null,
        null);
  }

  private String url() {
    return "http://" + HOST + ":" + port + "/hook";
  }

  private void dispatchHttps(KeyStore serverKeys, KeyStore hookKeys, KeyStore otherKeys)
      throws Exception {
    port = fixture.serveTls(tls(serverKeys, hookKeys), this::answer).getAddress().getPort();
    // The JVM default context holds the client key and trusts both certificates.
    NotificationDispatchService service =
        fixture.serviceWithDefaultTls(
            tls(hookKeys, hookKeys, otherKeys), new WebhookTargetValidator(true), publicHost());
    dispatch(service, Map.of("url", "https://" + HOST + ":" + port + "/hook"));
  }

  @Nested
  @DisplayName("Addresses a direct connection accepts")
  class ConnectionAddress {
    @Test
    void given_public_host_should_deliver_with_one_lookup() throws Exception {
      // Arrange
      Map<String, Object> configuration = Map.of("url", url());

      // Act
      dispatchThrough(publicHost(), configuration);

      // Assert
      assertEquals(1, received.size());
      assertEquals("/hook", received.get(0).path());
      assertEquals(1, fixture.lookups.get());
    }

    @Test
    void given_host_answering_an_internal_address_should_not_connect() throws Exception {
      // Arrange
      DnsResolver resolver = fixture.guarded(address(HOST, 127, 0, 0, 1));

      // Act
      dispatchThrough(resolver, Map.of("url", url()));

      // Assert
      assertEquals(0, received.size());
      assertEquals(1, fixture.lookups.get());
    }

    @Test
    void given_host_answering_public_and_internal_addresses_should_not_connect() throws Exception {
      // Arrange
      DnsResolver resolver =
          fixture.guarded(address(HOST, 93, 184, 216, 34), address(HOST, 10, 0, 0, 5));

      // Act
      dispatchThrough(resolver, Map.of("url", url()));

      // Assert
      assertEquals(0, received.size());
    }

    @Test
    void given_internal_targets_allowed_should_deliver_to_loopback() {
      // Arrange: the production wiring, no stubbed resolver
      NotificationDispatchService service = productionService(true);

      // Act
      dispatch(service, Map.of("url", "http://localhost:" + port + "/hook"));

      // Assert
      assertEquals(1, received.size());
    }

    @Test
    void given_internal_targets_not_allowed_should_not_deliver_to_loopback() {
      // Arrange: the production wiring with the default setting
      NotificationDispatchService service = productionService(false);

      // Act
      dispatch(service, Map.of("url", "http://localhost:" + port + "/hook"));

      // Assert
      assertEquals(0, received.size());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"127.0.0.1", "[::1]"})
    void given_internal_address_literal_should_not_deliver(String literal) {
      // Arrange: the production wiring, the early URL check set aside
      NotificationDispatchService service = productionService(false);

      // Act
      dispatch(service, Map.of("url", "http://" + literal + ":" + port + "/hook"));

      // Assert: the resolver refuses the address, whatever listens behind it
      assertEquals(0, received.size());
      assertTrue(
          logs.list.stream()
              .anyMatch(
                  event ->
                      causeChain(event.getThrowableProxy())
                          .anyMatch(
                              cause ->
                                  cause.getClassName().equals(UnknownHostException.class.getName())
                                      && cause.getMessage().contains("private or internal"))));
    }

    private static Stream<IThrowableProxy> causeChain(IThrowableProxy first) {
      return Stream.iterate(first, Objects::nonNull, IThrowableProxy::getCause);
    }

    @Test
    void given_internal_address_literal_with_internal_targets_allowed_should_deliver() {
      // Arrange: the same URL as the refused rows, with the setting on
      NotificationDispatchService service = productionService(true);

      // Act
      dispatch(service, Map.of("url", "http://127.0.0.1:" + port + "/hook"));

      // Assert
      assertEquals(1, received.size());
    }
  }

  @Nested
  @DisplayName("Calls through the selected proxy")
  class ProxySelection {
    @Test
    void given_proxy_selected_should_send_through_the_proxy() throws Exception {
      // Arrange
      NotificationDispatchService service =
          fixture.service(
              new WebhookTargetValidator(true),
              publicHost(),
              selecting(() -> List.of(localProxy())));

      // Act
      dispatch(service, Map.of("url", url()));

      // Assert
      assertEquals(List.of(url()), viaProxy);
      assertEquals(0, received.size());
      assertEquals(0, fixture.lookups.get()); // the proxy resolves the target
    }

    @Test
    void given_proxy_selection_that_turns_direct_should_not_connect() throws Exception {
      // Arrange: the first selection (the choice of client) is a proxy, the next one is direct
      AtomicInteger selections = new AtomicInteger();
      NotificationDispatchService service =
          fixture.service(
              new WebhookTargetValidator(true),
              publicHost(),
              selecting(
                  () ->
                      selections.getAndIncrement() == 0
                          ? List.of(localProxy())
                          : List.of(Proxy.NO_PROXY)));

      // Act
      dispatch(service, Map.of("url", "http://localhost:" + port + "/hook"));

      // Assert
      assertEquals(0, received.size());
      assertEquals(0, viaProxy.size());
    }
  }

  @Nested
  @DisplayName("Host lookup of the early check, within its budget")
  class LookupBudget {
    // A lookup that no interrupt ends: it holds its slot until the test is over.
    private HostResolver stuckLookup(CountDownLatch entered) {
      return host -> {
        entered.countDown();
        boolean interrupted = false;
        while (release.getCount() > 0) {
          try {
            release.await();
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
        return new InetAddress[] {address(HOST, 93, 184, 216, 34)};
      };
    }

    private void dispatchViaProxy(WebhookTargetValidator validator) throws Exception {
      dispatch(
          fixture.service(validator, publicHost(), selecting(() -> List.of(localProxy()))),
          Map.of("url", url()));
    }

    @Test
    void given_proxy_and_lookup_slower_than_the_budget_should_not_send() throws Exception {
      // Arrange: the proxy resolves the target, so the lookup of the check is the only guard
      CountDownLatch entered = new CountDownLatch(1);
      WebhookTargetValidator validator =
          new WebhookTargetValidator(false, stuckLookup(entered), Duration.ofMillis(100), 8);

      // Act
      dispatchViaProxy(validator);

      // Assert
      assertEquals(List.of(), viaProxy);
      assertEquals(0, received.size());
      assertThrows(IllegalArgumentException.class, () -> validator.validateUrl(url()));
    }

    @Test
    void given_proxy_and_lookup_slots_taken_should_not_send() throws Exception {
      // Arrange: one slot, held by a lookup that does not end
      CountDownLatch entered = new CountDownLatch(1);
      WebhookTargetValidator validator =
          new WebhookTargetValidator(false, stuckLookup(entered), Duration.ofSeconds(30), 1);
      fixture.executor.submit(() -> validator.validateUrl(url()));
      assertTrue(entered.await(10, TimeUnit.SECONDS));

      // Act
      dispatchViaProxy(validator);

      // Assert
      assertEquals(List.of(), viaProxy);
      assertEquals(0, received.size());
      assertThrows(IllegalArgumentException.class, () -> validator.validateUrl(url()));
    }

    @Test
    void given_proxy_and_public_answer_in_time_should_send_through_the_proxy() throws Exception {
      // Arrange
      WebhookTargetValidator validator =
          new WebhookTargetValidator(
              false,
              host -> new InetAddress[] {address(HOST, 93, 184, 216, 34)},
              Duration.ofSeconds(3),
              8);

      // Act
      dispatchViaProxy(validator);

      // Assert
      assertEquals(List.of(url()), viaProxy);
    }

    @Test
    void given_stalled_lookup_should_return_within_the_budget() throws Exception {
      // Arrange: a lookup that does not answer until the test releases it
      CountDownLatch stalled = new CountDownLatch(1);
      CountDownLatch asked = new CountDownLatch(1);
      WebhookTargetValidator validator =
          new WebhookTargetValidator(
              false,
              host -> {
                asked.countDown();
                await(stalled, 5);
                throw new UnknownHostException(host);
              },
              Duration.ofMillis(300),
              2);
      long start = System.nanoTime();

      // Act
      try {
        assertThrows(
            IllegalArgumentException.class,
            () -> validator.validateUrl("http://" + HOST + "/hook"));
      } finally {
        stalled.countDown();
      }

      // Assert
      assertTrue(asked.await(1, TimeUnit.SECONDS), "the lookup was not asked");
      long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      assertTrue(millis < 2000, "the early check returned after " + millis + " ms");
    }
  }

  @Nested
  @DisplayName("HTTPS targets")
  class HttpsTarget {
    @Test
    void given_https_target_with_a_certificate_for_the_url_host_should_deliver() throws Exception {
      // Arrange: the server asks for a client certificate, which only the JVM default context holds
      KeyStore hookKeys = keysFor(HOST);

      // Act
      dispatchHttps(hookKeys, hookKeys, keysFor("other.example.com"));

      // Assert
      assertEquals(1, received.size());
    }

    @Test
    void given_https_target_with_a_certificate_for_another_name_should_not_deliver()
        throws Exception {
      // Arrange: the certificate is trusted, the name is not the one of the URL (the address is)
      KeyStore hookKeys = keysFor(HOST);
      KeyStore otherKeys = keysFor("other.example.com");

      // Act
      dispatchHttps(otherKeys, hookKeys, otherKeys);

      // Assert
      assertEquals(0, received.size());
    }
  }

  @Nested
  @DisplayName("Status, cookies and redirects of the response")
  class ResponseHandling {
    @Test
    void given_error_status_should_log_it_and_not_send_again() throws Exception {
      // Arrange: 503 is the status a client retries on its own by default
      status = 503;

      // Act
      dispatchThrough(publicHost(), Map.of("url", url()));

      // Assert
      assertEquals(1, received.size());
      assertTrue(
          logs.list.stream()
              .anyMatch(
                  event ->
                      event.getThrowableProxy() != null
                          && event
                              .getThrowableProxy()
                              .getMessage()
                              .equals("Webhook notifier call failed with status 503")));
    }

    @Test
    void given_cookie_set_by_the_target_should_not_send_it_back() throws Exception {
      // Arrange
      NotificationDispatchService service =
          fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);

      // Act
      dispatch(service, Map.of("url", url()));
      dispatch(service, Map.of("url", url()));

      // Assert
      assertEquals(2, received.size());
      assertNull(received.get(1).cookie());
    }

    @Test
    void given_redirect_status_should_not_follow_it() throws Exception {
      // Arrange
      status = 302;

      // Act
      dispatchThrough(publicHost(), Map.of("url", url()));

      // Assert
      assertEquals(1, received.size());
      assertEquals("/hook", received.get(0).path());
    }
  }

  @Nested
  @DisplayName("Connections and call deadline")
  class ConnectionLifecycle {
    @Test
    void given_twelve_sequential_calls_should_release_each_lease() throws Exception {
      // Arrange
      NotificationDispatchService service =
          fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);

      // Act
      for (int i = 0; i < 12; i++) {
        dispatch(service, Map.of("url", url()));
      }

      // Assert
      assertEquals(12, received.size());
      assertEquals(0, service.deadlines.getQueue().size()); // every deadline task is cancelled
    }

    @Test
    void given_twenty_concurrent_calls_to_one_host_should_deliver_all_at_once() throws Exception {
      // Arrange: each call is held by the target until all twenty have arrived (twice the former
      // per-host cap of ten), so only calls that run together can all be in flight at once
      int calls = 20;
      CountDownLatch arrived = new CountDownLatch(calls);
      AtomicInteger inFlight = new AtomicInteger();
      AtomicInteger peak = new AtomicInteger();
      HttpHandler holding =
          exchange -> {
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            arrived.countDown();
            await(arrived, 2);
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            inFlight.decrementAndGet();
          };
      int holdingPort = fixture.serve(loopback4(), 0, holding).getAddress().getPort();
      NotificationDispatchService service =
          fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);
      List<Future<?>> running = new ArrayList<>();

      // Act
      for (int i = 0; i < calls; i++) {
        running.add(
            fixture.executor.submit(
                () ->
                    dispatch(
                        service, Map.of("url", "http://" + HOST + ":" + holdingPort + "/hook"))));
      }
      for (Future<?> call : running) {
        call.get(60, TimeUnit.SECONDS);
      }

      // Assert
      assertEquals(calls, peak.get());
    }

    @Test
    void given_service_closed_should_stop_the_deadline_thread() throws Exception {
      // Arrange
      NotificationDispatchService service =
          fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);

      // Act
      service.closeWebhookHttpClient();

      // Assert
      assertTrue(service.deadlines.isShutdown());
    }

    @Test
    void given_response_with_a_long_body_should_not_wait_for_it() throws Exception {
      // Arrange
      NotificationDispatchService service =
          fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);
      long start = System.nanoTime();

      // Act
      dispatch(service, Map.of("url", "http://" + HOST + ":" + port + "/slow"));

      // Assert
      long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
      assertTrue(seconds < 5, "the call returned after " + seconds + " s");
    }

    @ParameterizedTest(name = "via proxy: {0}")
    @ValueSource(booleans = {false, true})
    void given_two_sequential_calls_without_a_body_should_use_two_connections(boolean viaProxy)
        throws Exception {
      // Arrange: a target that answers 204, holds the connection open and counts the connections it
      // accepts
      try (ServerSocket target = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
        AtomicInteger connections = new AtomicInteger();
        fixture.executor.submit(() -> acceptKeepAlive(target, connections));
        Proxy chosen =
            new Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", target.getLocalPort()));
        NotificationDispatchService service =
            fixture.service(
                new WebhookTargetValidator(true),
                publicHost(),
                viaProxy ? selecting(() -> List.of(chosen)) : DIRECT);
        String url = "http://" + HOST + ":" + (viaProxy ? 80 : target.getLocalPort()) + "/hook";

        // Act
        dispatch(service, Map.of("url", url));
        dispatch(service, Map.of("url", url));

        // Assert
        assertEquals(2, connections.get());
        assertEquals(viaProxy ? 0 : 2, fixture.lookups.get());
      }
    }

    // Answers every request with 204 and holds the connection open.
    private void acceptKeepAlive(ServerSocket socket, AtomicInteger connections) {
      try {
        while (true) {
          Socket client = socket.accept();
          connections.incrementAndGet();
          fixture.executor.submit(() -> answerNoContent(client));
        }
      } catch (IOException e) {
        // the socket is closed: the test is over
      }
    }

    private void answerNoContent(Socket client) {
      try (client) {
        InputStream in = client.getInputStream();
        while (true) {
          StringBuilder head = new StringBuilder();
          int next;
          while (!head.toString().endsWith("\r\n\r\n")) {
            if ((next = in.read()) < 0) {
              return;
            }
            head.append((char) next);
          }
          int length = 0;
          for (String line : head.toString().split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
              length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
            }
          }
          in.readNBytes(length);
          client.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n".getBytes(US_ASCII));
          client.getOutputStream().flush();
        }
      } catch (IOException e) {
        // the client closed the connection
      }
    }

    @Test
    void given_status_received_should_close_the_connection() throws Exception {
      // Arrange: a target that answers a status and a body it never sends, then waits for the
      // client
      try (ServerSocket target = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        Future<Boolean> closedByClient = fixture.executor.submit(() -> clientCloses(target));
        NotificationDispatchService service =
            fixture.service(new WebhookTargetValidator(true), publicHost(), DIRECT);

        // Act
        dispatch(service, Map.of("url", "http://" + HOST + ":" + target.getLocalPort() + "/hook"));

        // Assert
        assertTrue(closedByClient.get(10, TimeUnit.SECONDS));
      }
    }

    private static boolean clientCloses(ServerSocket socket) throws IOException {
      try (Socket client = socket.accept()) {
        client.setSoTimeout(5000);
        InputStream in = client.getInputStream();
        StringBuilder head = new StringBuilder();
        int next;
        while (!head.toString().endsWith("\r\n\r\n") && (next = in.read()) >= 0) {
          head.append((char) next); // the request head, up to its empty line
        }
        client
            .getOutputStream()
            .write(
                "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
        while (in.read() >= 0) {
          // the request body, until the client closes
        }
        return true;
      } catch (SocketTimeoutException e) {
        return false;
      }
    }

    @Test
    void given_target_sending_headers_one_byte_at_a_time_should_stop_at_the_deadline()
        throws Exception {
      // Arrange: a deadline of one second, a target that sends a header line forever, one byte
      // every
      // 100 ms (below the socket timeout), for 10 s at most
      try (ServerSocket dripping = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        fixture.executor.submit(() -> drip(dripping));
        NotificationDispatchService service =
            fixture.service(
                new WebhookTargetValidator(true), publicHost(), DIRECT, Duration.ofSeconds(1));
        long start = System.nanoTime();

        // Act
        dispatch(
            service, Map.of("url", "http://" + HOST + ":" + dripping.getLocalPort() + "/hook"));

        // Assert
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
        assertTrue(seconds < 5, "the call returned after " + seconds + " s");
        assertTrue(
            logs.list.stream()
                .anyMatch(
                    event ->
                        event.getThrowableProxy() != null
                            && event.getThrowableProxy().getMessage().contains("deadline")));
      }
    }

    // The pace of the bytes is a wait on the latch of the test: it ends as soon as the test is
    // over.
    private void drip(ServerSocket socket) {
      try (Socket client = socket.accept()) {
        OutputStream out = client.getOutputStream();
        out.write("HTTP/1.1 200 OK\r\nX-Slow: ".getBytes(StandardCharsets.US_ASCII));
        for (int i = 0; i < 100; i++) {
          out.write('a');
          out.flush();
          if (release.await(100, TimeUnit.MILLISECONDS)) {
            return;
          }
        }
      } catch (IOException e) {
        // the client closed the connection
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}

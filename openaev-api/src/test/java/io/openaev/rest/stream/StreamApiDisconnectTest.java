package io.openaev.rest.stream;

import static io.openaev.rest.stream.StreamApi.STREAM_URI;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.service.StreamService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.reactivestreams.Subscription;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.Disposable;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * Checks that a stream consumer is dropped from {@link StreamService} once its client goes away.
 * The stream never completes on its own, so a client leaving is seen by Reactor as a cancel, not a
 * termination.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Stream consumer cleanup")
class StreamApiDisconnectTest extends IntegrationTest {

  private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(10);

  @Autowired private StreamService streamService;

  @LocalServerPort private int port;

  @Value("${openaev.admin.token}")
  private String adminToken;

  @SuppressWarnings("unchecked")
  private Map<String, Object> consumers() {
    return (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
  }

  // Consumers are keyed per stream, by session id then a per-stream suffix.
  private List<Object> consumersOf(String sessionId) {
    return consumers().entrySet().stream()
        .filter(entry -> entry.getKey().startsWith(sessionId + "/"))
        .map(Map.Entry::getValue)
        .toList();
  }

  private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
    Instant deadline = Instant.now().plus(CLEANUP_TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) {
        return true;
      }
      Thread.sleep(200);
    }
    return condition.getAsBoolean();
  }

  @Nested
  @DisplayName("Reactor subscription")
  class ReactorSubscription {

    @Test
    @DisplayName("Cancelling the merged stream removes its consumer")
    void given_cancelledSubscription_should_removeConsumer() {
      // Arrange
      String sessionId = "cancel-" + System.nanoTime();
      Disposable subscription =
          Flux.merge(
                  streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID),
                  streamService.makePingFlux())
              .subscribe();
      assertThat(consumersOf(sessionId)).hasSize(1);

      // Act
      subscription.dispose();

      // Assert
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("Completing the data stream removes its consumer")
    @SuppressWarnings("unchecked")
    void given_completedDataStream_should_removeConsumer() {
      // Arrange
      String sessionId = "complete-" + System.nanoTime();
      streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe();
      FluxSink<Object> sink =
          (FluxSink<Object>)
              ReflectionTestUtils.invokeMethod(consumersOf(sessionId).getFirst(), "fluxSink");

      // Act
      sink.complete();

      // Assert
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("Closing one stream of a session keeps its other streams")
    void given_twoStreamsOfOneSession_should_keepTheOtherWhenOneCloses() {
      // Arrange
      String sessionId = "tabs-" + System.nanoTime();
      Disposable firstTab =
          streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe();
      Disposable secondTab =
          streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe();
      assertThat(consumersOf(sessionId)).hasSize(2);

      // Act
      firstTab.dispose();

      // Assert
      assertThat(consumersOf(sessionId)).hasSize(1);
      secondTab.dispose();
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("Closing the newer stream of a session keeps the older one")
    void given_newerStreamClosed_should_keepTheOlderStream() {
      // Arrange
      String sessionId = "tabs-newer-" + System.nanoTime();
      Disposable olderTab =
          streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe();
      Disposable newerTab =
          streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe();

      // Act
      newerTab.dispose();

      // Assert
      assertThat(consumersOf(sessionId)).hasSize(1);
      olderTab.dispose();
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("Opening more streams than the cap closes the whole oldest stream of the session")
    void given_moreStreamsThanTheCap_should_closeTheOldest() throws InterruptedException {
      // Arrange
      String sessionId = "tabs-cap-" + System.nanoTime();
      AtomicBoolean oldestClosed = new AtomicBoolean();
      streamService
          .makeStream(sessionId, Tenant.DEFAULT_TENANT_UUID)
          .subscribe(event -> {}, error -> {}, () -> oldestClosed.set(true));
      List<Disposable> newer = new ArrayList<>();

      // Act
      for (int i = 0; i < StreamService.MAX_STREAMS_PER_SESSION; i++) {
        newer.add(streamService.makeStream(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe());
      }

      // Assert
      assertThat(waitFor(oldestClosed::get)).as("oldest stream closed").isTrue();
      assertThat(consumersOf(sessionId)).hasSize(StreamService.MAX_STREAMS_PER_SESSION);
      newer.forEach(Disposable::dispose);
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("The cap counts the streams of each tenant apart")
    void given_streamsOnTwoTenants_should_capEachTenantApart() {
      // Arrange
      String sessionId = "tabs-tenants-" + System.nanoTime();
      AtomicBoolean oldestClosed = new AtomicBoolean();
      List<Disposable> streams = new ArrayList<>();
      streams.add(
          streamService
              .makeStream(sessionId, Tenant.DEFAULT_TENANT_UUID)
              .subscribe(event -> {}, error -> {}, () -> oldestClosed.set(true)));
      for (int i = 1; i < StreamService.MAX_STREAMS_PER_SESSION; i++) {
        streams.add(streamService.makeStream(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe());
      }

      // Act
      streams.add(streamService.makeStream(sessionId, "other-tenant-" + sessionId).subscribe());

      // Assert
      assertThat(oldestClosed).isFalse();
      assertThat(consumersOf(sessionId)).hasSize(StreamService.MAX_STREAMS_PER_SESSION + 1);
      streams.forEach(Disposable::dispose);
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("A client gone before its stream registers leaves no consumer")
    void given_clientGoneBeforeRegistration_should_notKeepItsConsumer() {
      // Arrange
      String sessionId = "gone-" + System.nanoTime();

      // Act
      streamService
          .makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID)
          .subscribe(
              new BaseSubscriber<>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                  cancel();
                }
              });

      // Assert
      assertThat(consumersOf(sessionId)).isEmpty();
    }

    @Test
    @DisplayName("Evicting a stream whose client stopped reading drops it at once")
    @SuppressWarnings("unchecked")
    void given_stalledStreamEvicted_should_dropItAtOnce() {
      // Arrange
      String sessionId = "stalled-" + System.nanoTime();
      streamService
          .makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID)
          .subscribe(
              new BaseSubscriber<>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                  // Requests nothing: a client that stopped reading.
                }
              });
      FluxSink<Object> stalled =
          (FluxSink<Object>)
              ReflectionTestUtils.invokeMethod(consumersOf(sessionId).getFirst(), "fluxSink");
      stalled.next("queued");
      List<Disposable> newer = new ArrayList<>();

      // Act
      for (int i = 0; i < StreamService.MAX_STREAMS_PER_SESSION; i++) {
        newer.add(streamService.makeDataFlux(sessionId, Tenant.DEFAULT_TENANT_UUID).subscribe());
      }

      // Assert
      assertThat(consumersOf(sessionId)).hasSize(StreamService.MAX_STREAMS_PER_SESSION);
      newer.forEach(Disposable::dispose);
      assertThat(consumersOf(sessionId)).isEmpty();
    }
  }

  @Nested
  @DisplayName("HTTP client")
  class HttpClient {

    @Test
    @DisplayName("Closing the connection removes the consumer")
    void given_clientDisconnect_should_removeConsumer() throws Exception {
      // Arrange
      int before = consumers().size();
      try (Socket socket = new Socket("localhost", port)) {
        // Bounds the reads below if the server keeps the connection open without sending.
        socket.setSoTimeout((int) CLEANUP_TIMEOUT.toMillis());
        OutputStream out = socket.getOutputStream();
        out.write(
            ("GET "
                    + STREAM_URI
                    + " HTTP/1.1\r\n"
                    + "Host: localhost\r\n"
                    + "Accept: text/event-stream\r\n"
                    + "Authorization: Bearer "
                    + adminToken
                    + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
        BufferedReader in =
            new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        assertThat(in.readLine()).startsWith("HTTP/1.1 200");
        String line;
        while ((line = in.readLine()) != null && !line.startsWith("event:ping")) {
          // skip headers and events until the first ping
        }
        assertThat(line).isEqualTo("event:ping");
        assertThat(consumers()).hasSize(before + 1);

        // Act
      }

      // Assert
      assertThat(waitFor(() -> consumers().size() == before))
          .as("consumer still registered %s after the client disconnected", CLEANUP_TIMEOUT)
          .isTrue();
    }
  }
}

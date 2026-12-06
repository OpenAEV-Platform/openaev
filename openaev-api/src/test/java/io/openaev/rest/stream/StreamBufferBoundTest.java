package io.openaev.rest.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.DefaultOpenAEVPrincipal;
import io.openaev.database.model.Tenant;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.FluxSink;

/** The events queued for a subscriber that requests nothing, against the buffer size. */
@DisplayName("Stream buffer bound")
class StreamBufferBoundTest {

  private static final int BUFFER_SIZE = StreamService.DEFAULT_BUFFER_SIZE;

  private StreamService streamService;

  @BeforeEach
  void aStreamServiceAndACaller() {
    streamService =
        new StreamService(null, mock(UserService.class), null, null, null, new ObjectMapper());
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new DefaultOpenAEVPrincipal("buffer-bound-user", List.of(), false, "en"),
                null,
                List.of()));
  }

  @AfterEach
  void clearTheCaller() {
    SecurityContextHolder.clearContext();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> consumers() {
    return (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
  }

  @SuppressWarnings("unchecked")
  private FluxSink<Object> registeredSink() {
    return (FluxSink<Object>)
        ReflectionTestUtils.invokeMethod(consumers().values().iterator().next(), "fluxSink");
  }

  @Test
  @DisplayName("given more events than the buffer size, should complete the stream and free it")
  void given_moreEventsThanTheBufferSize_should_completeTheStreamAndFreeIt() {
    // Arrange
    AtomicBoolean completed = new AtomicBoolean();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    streamService
        .makeDataFlux("buffer-bound", Tenant.DEFAULT_TENANT_UUID)
        .subscribe(
            new BaseSubscriber<>() {
              @Override
              protected void hookOnSubscribe(Subscription subscription) {
                // Requests nothing: a client that stopped reading.
              }

              @Override
              protected void hookOnComplete() {
                completed.set(true);
              }

              @Override
              protected void hookOnError(Throwable throwable) {
                failure.set(throwable);
              }
            });
    FluxSink<Object> sink = registeredSink();

    // Act
    for (int i = 0; i <= BUFFER_SIZE; i++) {
      sink.next("event-" + i);
    }

    // Assert
    assertThat(completed).as("the stream completed").isTrue();
    assertThat(failure.get()).as("no error signal").isNull();
    assertThat(consumers()).as("registered streams").isEmpty();
  }

  @Test
  @DisplayName("given fewer events than the buffer size, should deliver every one in order")
  void given_fewerEventsThanTheBufferSize_should_deliverEveryOneInOrder() {
    // Arrange
    List<Object> received = new ArrayList<>();
    BaseSubscriber<Object> slow =
        new BaseSubscriber<>() {
          @Override
          protected void hookOnSubscribe(Subscription subscription) {
            // Requests nothing until the events are queued.
          }

          @Override
          protected void hookOnNext(Object value) {
            received.add(value);
          }
        };
    streamService.makeDataFlux("buffer-below", Tenant.DEFAULT_TENANT_UUID).subscribe(slow);
    FluxSink<Object> sink = registeredSink();
    for (int i = 0; i < BUFFER_SIZE; i++) {
      sink.next("event-" + i);
    }

    // Act
    slow.request(Long.MAX_VALUE);

    // Assert
    assertThat(received).hasSize(BUFFER_SIZE);
    assertThat(received.getFirst()).isEqualTo("event-0");
    assertThat(received.getLast()).isEqualTo("event-" + (BUFFER_SIZE - 1));
    assertThat(consumers()).as("registered streams").hasSize(1);
    slow.dispose();
  }

  @Test
  @DisplayName("given a stream closed by the bound, should give its permit back")
  void given_streamClosedByTheBound_should_giveItsPermitBack() {
    // Arrange
    StreamPermits permits = new StreamPermits(StreamPermits.DEFAULT_MAX_PER_PRINCIPAL);
    StreamPermits.Permit permit = permits.acquire("buffer-bound-user");
    permit
        .releasedWhenDone(streamService.makeDataFlux("buffer-permit", Tenant.DEFAULT_TENANT_UUID))
        .subscribe(
            new BaseSubscriber<>() {
              @Override
              protected void hookOnSubscribe(Subscription subscription) {
                // Requests nothing: a client that stopped reading.
              }
            });
    FluxSink<Object> sink = registeredSink();
    assertThat(permits.heldBy("buffer-bound-user")).as("permits held").isEqualTo(1);

    // Act
    for (int i = 0; i <= BUFFER_SIZE; i++) {
      sink.next("event-" + i);
    }

    // Assert
    assertThat(permits.heldBy("buffer-bound-user")).as("permits held after the close").isZero();
  }

  @Test
  @DisplayName("given a buffer size property below 1, should refuse to start")
  void given_aBufferSizePropertyBelow1_should_refuseToStart() {
    // Arrange: the bean is built by a container that reads the property, as at startup
    try (var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("test", Map.of("openaev.stream.buffer-size", "0")));
      context.registerBean(
          StreamService.class,
          () ->
              new StreamService(
                  null, mock(UserService.class), null, null, null, new ObjectMapper()));

      // Act + Assert
      assertThatThrownBy(context::refresh)
          .as("start with a buffer size property of 0")
          .hasRootCauseInstanceOf(IllegalStateException.class)
          .hasStackTraceContaining("openaev.stream.buffer-size");
    }
  }

  @Test
  @DisplayName("given a flux subscribed twice, should bound each subscription on its own")
  void given_aFluxSubscribedTwice_should_boundEachSubscriptionOnItsOwn() {
    // Arrange
    AtomicBoolean firstCompleted = new AtomicBoolean();
    AtomicBoolean secondCompleted = new AtomicBoolean();
    var flux = streamService.makeDataFlux("buffer-twice", Tenant.DEFAULT_TENANT_UUID);
    flux.subscribe(noRequest(firstCompleted));
    FluxSink<Object> first = registeredSink();
    for (int i = 0; i <= BUFFER_SIZE; i++) {
      first.next("event-" + i);
    }
    assertThat(firstCompleted).as("the first subscription completed").isTrue();

    // Act
    flux.subscribe(noRequest(secondCompleted));

    // Assert
    assertThat(consumers()).as("registered streams").hasSize(1);
    registeredSink().next("event-0");
    assertThat(secondCompleted).as("the second subscription completed").isFalse();
  }

  private static BaseSubscriber<Object> noRequest(AtomicBoolean completed) {
    return new BaseSubscriber<>() {
      @Override
      protected void hookOnSubscribe(Subscription subscription) {
        // Requests nothing.
      }

      @Override
      protected void hookOnComplete() {
        completed.set(true);
      }
    };
  }
}

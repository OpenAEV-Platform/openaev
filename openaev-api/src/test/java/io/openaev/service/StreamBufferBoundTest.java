package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.DefaultOpenAEVPrincipal;
import io.openaev.database.model.Tenant;
import io.openaev.service.attackpath.AttackPathAccessControl;
import io.openaev.service.exception.TooManyStreamsException;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.service.stream.StreamVisibilityService;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperation;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationEvent;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import org.springframework.beans.factory.annotation.QualifierAnnotationAutowireCandidateResolver;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import reactor.core.publisher.BaseSubscriber;

/** The events queued for a subscriber that requests nothing, against the buffer size. */
@DisplayName("Stream buffer bound")
class StreamBufferBoundTest {

  private static final int BUFFER_SIZE = StreamService.DEFAULT_BUFFER_SIZE;
  private static final int OPERATOR_HOLD = 600;
  private static final String CALLER_ID = "buffer-bound-user";
  // With a single permit, the next acquire tells whether the caller's permit is held.
  private static final int ONE_PERMIT = 1;

  private StreamService streamService;

  @BeforeEach
  void aStreamServiceAndACaller() {
    streamService =
        new StreamService(
            null, mock(UserService.class), null, null, null, new ObjectMapper(), null, BUFFER_SIZE);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new DefaultOpenAEVPrincipal(CALLER_ID, List.of(), false, "en"), null, List.of()));
  }

  @AfterEach
  void clearTheCaller() {
    SecurityContextHolder.clearContext();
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

    // Act
    publishEvents(BUFFER_SIZE + 1);

    // Assert
    assertThat(completed).as("the stream completed").isTrue();
    assertThat(failure.get()).as("no error signal").isNull();
    assertThat(streamService.countRegisteredStreams()).as("registered streams").isZero();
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
    publishEvents(BUFFER_SIZE);

    // Act
    slow.request(Long.MAX_VALUE);

    // Assert
    assertThat(received).hasSize(BUFFER_SIZE);
    assertThat(eventName(received.getFirst())).isEqualTo("event-0");
    assertThat(eventName(received.getLast())).isEqualTo("event-" + (BUFFER_SIZE - 1));
    assertThat(streamService.countRegisteredStreams()).as("registered streams").isEqualTo(1);
    slow.dispose();
  }

  @Test
  @DisplayName("given a stream closed by the bound, should give its permit back")
  void given_streamClosedByTheBound_should_giveItsPermitBack() {
    // Arrange
    StreamPermits permits = new StreamPermits(ONE_PERMIT);
    StreamPermits.Permit permit = permits.acquire(CALLER_ID);
    permit
        .releasedWhenDone(streamService.makeDataFlux("buffer-permit", Tenant.DEFAULT_TENANT_UUID))
        .subscribe(
            new BaseSubscriber<>() {
              @Override
              protected void hookOnSubscribe(Subscription subscription) {
                // Requests nothing: a client that stopped reading.
              }
            });
    assertThatThrownBy(() -> permits.acquire(CALLER_ID))
        .as("permits held")
        .isInstanceOf(TooManyStreamsException.class);

    // Act
    publishEvents(BUFFER_SIZE + 1);

    // Assert
    assertThatCode(() -> permits.acquire(CALLER_ID))
        .as("permits held after the close")
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("given a response closed by the bound, should give its permit back at once")
  void given_responseClosedByTheBound_should_giveItsPermitBackAtOnce() {
    // Arrange
    StreamPermits permits = new StreamPermits(ONE_PERMIT);
    StreamPermits.Permit permit = permits.acquire(CALLER_ID);
    AtomicBoolean completed = new AtomicBoolean();
    permit
        .releasedWhenDone(streamService.makeStream("buffer-response", Tenant.DEFAULT_TENANT_UUID))
        .subscribe(noRequest(completed));
    assertThatThrownBy(() -> permits.acquire(CALLER_ID))
        .as("permits held")
        .isInstanceOf(TooManyStreamsException.class);

    // Act: past the bound, and past the few hundred events the operators in front of the response
    // hold
    publishEvents(BUFFER_SIZE + OPERATOR_HOLD + 1);

    // Assert
    assertThatCode(() -> permits.acquire(CALLER_ID))
        .as("permits held after the close")
        .doesNotThrowAnyException();
    assertThat(completed).as("the response completed").isTrue();
    assertThat(streamService.countRegisteredStreams()).as("registered streams").isZero();
  }

  @Test
  @DisplayName("given a buffer size property below 1, should refuse to start")
  void given_aBufferSizePropertyBelow1_should_refuseToStart() {
    // Arrange: the bean is built by a container that reads the property, as at startup. It resolves
    // @Value alone, so the mocks it holds get nothing injected.
    try (var context = new GenericApplicationContext()) {
      context
          .getDefaultListableBeanFactory()
          .setAutowireCandidateResolver(new QualifierAnnotationAutowireCandidateResolver());
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource("test", Map.of("openaev.stream.buffer-size", "0")));
      Stream.of(
              PermissionService.class,
              UserService.class,
              AttackPathAccessControl.class,
              StreamClearanceService.class,
              StreamVisibilityService.class,
              ObjectMapper.class,
              StreamPermits.class)
          .forEach(type -> registerMock(context, type));
      context.registerBean(StreamService.class);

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
    publishEvents(BUFFER_SIZE + 1);
    assertThat(firstCompleted).as("the first subscription completed").isTrue();

    // Act
    flux.subscribe(noRequest(secondCompleted));

    // Assert
    assertThat(streamService.countRegisteredStreams()).as("registered streams").isEqualTo(1);
    publishEvents(1);
    assertThat(secondCompleted).as("the second subscription completed").isFalse();
  }

  // Events of the caller, through the fan-out of the bulk-operation listener: event-0, event-1...
  private void publishEvents(int count) {
    Instant now = Instant.now();
    for (int i = 0; i < count; i++) {
      streamService.listenBulkOperation(
          new BulkOperationEvent(
              new BulkOperation(
                  "event-" + i,
                  "delete",
                  "buffer-bound",
                  1,
                  1,
                  BulkOperationStatus.COMPLETED,
                  now,
                  now,
                  null,
                  CALLER_ID)));
    }
  }

  private static String eventName(Object event) {
    return ((BulkOperation) ((ServerSentEvent<?>) event).data()).id();
  }

  private static <T> void registerMock(GenericApplicationContext context, Class<T> type) {
    context.registerBean(type, () -> mock(type));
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

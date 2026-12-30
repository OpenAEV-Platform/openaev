package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;

@DisplayName("The executor of async handlers and the streams that park in it")
class MvcConfigAsyncExecutorTest {

  /** More than the 20 platform threads the executor used to have. */
  private static final int OPEN_STREAMS = 60;

  @Test
  @DisplayName("open streams do not stop a later handler from running")
  void openStreamsLeaveRoomForAnotherHandler() throws InterruptedException {
    ConcurrentTaskExecutor executor = new MvcConfig().getTaskExecutor();
    CountDownLatch streamsParked = new CountDownLatch(OPEN_STREAMS);
    CountDownLatch streamsEnd = new CountDownLatch(1);
    for (int i = 0; i < OPEN_STREAMS; i++) {
      executor.execute(
          () -> {
            streamsParked.countDown();
            try {
              streamsEnd.await(); // a relay parked in its upstream read()
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
    }
    try {
      assertThat(streamsParked.await(10, TimeUnit.SECONDS))
          .as("every one of the %d streams got a thread", OPEN_STREAMS)
          .isTrue();

      // The chat message sent while those streams are open.
      CountDownLatch messageRan = new CountDownLatch(1);
      executor.execute(messageRan::countDown);
      assertThat(messageRan.await(10, TimeUnit.SECONDS))
          .as("a handler started while %d streams are parked", OPEN_STREAMS)
          .isTrue();
    } finally {
      streamsEnd.countDown();
    }
  }

  @Test
  @DisplayName("handlers run on virtual threads, which cost nothing while parked")
  void handlersRunOnVirtualThreads() throws InterruptedException {
    ConcurrentTaskExecutor executor = new MvcConfig().getTaskExecutor();
    AtomicBoolean virtual = new AtomicBoolean();
    CountDownLatch ran = new CountDownLatch(1);
    executor.execute(
        () -> {
          virtual.set(Thread.currentThread().isVirtual());
          ran.countDown();
        });
    assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(virtual).isTrue();
  }
}

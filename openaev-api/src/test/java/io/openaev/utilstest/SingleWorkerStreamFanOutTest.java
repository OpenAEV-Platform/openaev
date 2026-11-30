package io.openaev.utilstest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@DisplayName("Single worker stream fan-out")
class SingleWorkerStreamFanOutTest {

  private ThreadPoolTaskExecutor executor;

  @BeforeEach
  void streamExecutorSizedAsInProduction() {
    executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(5);
    executor.setMaxPoolSize(10);
    executor.setQueueCapacity(100);
    executor.initialize();
    // Five workers exist before the test enters, as they do once a context has served events
    CountDownLatch started = new CountDownLatch(5);
    CountDownLatch release = new CountDownLatch(1);
    for (int i = 0; i < 5; i++) {
      executor.execute(
          () -> {
            started.countDown();
            await(release);
          });
    }
    await(started);
    release.countDown();
  }

  @AfterEach
  void shutDown() {
    executor.shutdown();
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Nested
  @DisplayName("Entered")
  class Entered {

    @Test
    @DisplayName("given a slow first task, should not start the second before the first ends")
    void given_slowFirstTask_should_notStartTheSecondBeforeTheFirstEnds() throws Exception {
      // Arrange
      List<String> order = Collections.synchronizedList(new ArrayList<>());
      CountDownLatch firstStarted = new CountDownLatch(1);
      CountDownLatch releaseFirst = new CountDownLatch(1);
      CountDownLatch secondDone = new CountDownLatch(1);
      try (SingleWorkerStreamFanOut ignored = SingleWorkerStreamFanOut.enter(executor)) {
        // Act
        executor.execute(
            () -> {
              firstStarted.countDown();
              await(releaseFirst);
              order.add("first ends");
            });
        await(firstStarted);
        executor.execute(
            () -> {
              order.add("second starts");
              secondDone.countDown();
            });
        // The second task is queued behind the first one, which is running
        assertThat(secondDone.await(200, TimeUnit.MILLISECONDS)).isFalse();
        releaseFirst.countDown();
        await(secondDone);

        // Assert
        assertThat(order).containsExactly("first ends", "second starts");
      }
    }

    @Test
    @DisplayName("given the fan-out left, should give the pool its sizes back")
    void given_fanOutLeft_should_giveThePoolItsSizesBack() throws Exception {
      // Act
      SingleWorkerStreamFanOut.enter(executor).close();

      // Assert
      assertThat(executor.getThreadPoolExecutor().getCorePoolSize()).isEqualTo(5);
      assertThat(executor.getThreadPoolExecutor().getMaximumPoolSize()).isEqualTo(10);
    }
  }
}

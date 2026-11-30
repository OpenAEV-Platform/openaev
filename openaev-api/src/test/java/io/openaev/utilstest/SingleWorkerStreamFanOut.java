package io.openaev.utilstest;

import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Makes the stream executor run its tasks one at a time, in the order they were submitted, for the
 * length of a test.
 *
 * <p>The stream fan-out of an event runs on the executor, and the executor has several workers, so
 * the fan-out of a later event can finish before the fan-out of an earlier one. A test that checks
 * that a consumer did NOT receive an event, by waiting for a later event it did receive, is only
 * sound when the later fan-out cannot overtake the earlier one. With one worker, the fan-out of an
 * event is complete when the fan-out of the next event has started.
 *
 * <p>The executor bean is shared by every test of the Spring context, so {@link #close()} must put
 * the pool sizes back.
 */
public final class SingleWorkerStreamFanOut implements AutoCloseable {

  private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(10);

  private final ThreadPoolExecutor pool;
  private final int corePoolSize;
  private final int maximumPoolSize;

  private SingleWorkerStreamFanOut(ThreadPoolExecutor pool) {
    this.pool = pool;
    this.corePoolSize = pool.getCorePoolSize();
    this.maximumPoolSize = pool.getMaximumPoolSize();
  }

  /**
   * Shrinks the pool to one worker and returns once the other workers have left, so no task runs
   * beside another.
   */
  public static SingleWorkerStreamFanOut enter(ThreadPoolTaskExecutor streamExecutor)
      throws InterruptedException {
    SingleWorkerStreamFanOut fanOut =
        new SingleWorkerStreamFanOut(streamExecutor.getThreadPoolExecutor());
    fanOut.pool.setCorePoolSize(1);
    fanOut.pool.setMaximumPoolSize(1);
    long deadline = System.nanoTime() + SETTLE_TIMEOUT.toNanos();
    while (fanOut.pool.getPoolSize() > 1) {
      if (System.nanoTime() > deadline) {
        fanOut.close();
        throw new IllegalStateException(
            "The stream executor runs " + fanOut.pool.getPoolSize() + " workers");
      }
      Thread.sleep(10);
    }
    return fanOut;
  }

  /** Gives the pool its sizes back: the maximum first, a core size above it is refused. */
  @Override
  public void close() {
    pool.setMaximumPoolSize(maximumPoolSize);
    pool.setCorePoolSize(corePoolSize);
  }
}

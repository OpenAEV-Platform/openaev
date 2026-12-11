package io.openaev.rest.user;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * One side of a pair of concurrent requests: a piece of work on its own thread, so on its own
 * database connection. A side either sends a request, or holds a transaction open once its write is
 * done, until it is released.
 *
 * <p>The {@code TestHelper} suffix marks the class as test plumbing for the write and read
 * detectors of the test runs, as for the other test helpers.
 */
final class TransactionSideTestHelper<T> {

  static final int LONGEST_SECONDS = 60;

  private final FutureTask<T> task;
  private final Thread thread;

  private TransactionSideTestHelper(Callable<T> work) {
    task = new FutureTask<>(work);
    thread = new Thread(task);
    thread.start();
  }

  static <T> TransactionSideTestHelper<T> start(Callable<T> work) {
    return new TransactionSideTestHelper<>(work);
  }

  /**
   * Runs the write in a transaction of the tenant, as the caller of the current thread, and holds
   * that transaction open until {@code release} counts down. Returns once the write is done.
   */
  static TransactionSideTestHelper<Void> holdOpen(
      TenantScopedTransaction tenantTx,
      String tenantId,
      CountDownLatch release,
      Consumer<TxCtx> write)
      throws Exception {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    CountDownLatch written = new CountDownLatch(1);
    TransactionSideTestHelper<Void> side =
        start(
            () -> {
              SecurityContextHolder.getContext().setAuthentication(caller);
              try {
                TxCtx ctx = TxCtx.forTenant(tenantId);
                tenantTx.execute(
                    ctx,
                    () -> {
                      write.accept(ctx);
                      written.countDown();
                      awaitRelease(release);
                    });
                return null;
              } finally {
                SecurityContextHolder.clearContext();
              }
            });
    await()
        .atMost(LONGEST_SECONDS, SECONDS)
        .until(() -> written.getCount() == 0 || side.task.isDone());
    if (written.getCount() != 0) {
      side.answer();
    }
    return side;
  }

  /**
   * Whether the side answers within the delay, counted once it is seen running the service method:
   * a side that has not reached that method yet is not taken as waiting.
   */
  boolean answersWithin(int seconds, Class<?> service, String method) throws Exception {
    await().atMost(LONGEST_SECONDS, SECONDS).until(() -> task.isDone() || runs(service, method));
    try {
      task.get(seconds, SECONDS);
      return true;
    } catch (TimeoutException e) {
      assertThat(runs(service, method)).as("witness: the side waits in %s", method).isTrue();
      return false;
    }
  }

  T answer() throws Exception {
    return task.get(LONGEST_SECONDS, SECONDS);
  }

  /** Waits for the thread to end, whatever its outcome, so the cleanup finds no open side. */
  void end() throws InterruptedException {
    thread.join(SECONDS.toMillis(LONGEST_SECONDS));
  }

  private boolean runs(Class<?> service, String method) {
    return Arrays.stream(thread.getStackTrace())
        .anyMatch(
            frame ->
                frame.getClassName().equals(service.getName())
                    && frame.getMethodName().equals(method));
  }

  private static void awaitRelease(CountDownLatch release) {
    try {
      if (!release.await(LONGEST_SECONDS, SECONDS)) {
        throw new IllegalStateException("the held transaction was not released in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}

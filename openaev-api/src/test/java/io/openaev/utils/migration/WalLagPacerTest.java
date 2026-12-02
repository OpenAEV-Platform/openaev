package io.openaev.utils.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.utils.migration.WalLagPacer.Clock;
import io.openaev.utils.migration.WalLagPacer.ConnectionCheck;
import io.openaev.utils.migration.WalLagPacer.LagSource;
import io.openaev.utils.migration.WalLagPacer.WalLag;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

@DisplayName("WalLagPacer: the wait between the batches of a data migration")
class WalLagPacerTest {

  private static final long BOUND = 1_000;
  private static final Duration WARN_AFTER = Duration.ofMinutes(30);

  private ListAppender<ILoggingEvent> logs;
  private Level loggerLevel;

  /** A clock that moves only when the pacer sleeps. */
  private static final class VirtualClock implements Clock {
    private long nanos;
    private final List<Duration> sleeps = new ArrayList<>();

    @Override
    public long nanoTime() {
      return nanos;
    }

    @Override
    public void sleep(Duration duration) {
      sleeps.add(duration);
      nanos += duration.toNanos();
      if (nanos > Duration.ofHours(1).toNanos()) {
        // A pacer that waits an hour on a virtual clock will never stop: fail instead of spinning
        throw new AssertionError("the pacer was still waiting after a virtual hour");
      }
    }
  }

  /** Reads the next lag of a script; the last one repeats. */
  private static final class ScriptedLag implements LagSource {
    private final long[] bytes;
    private final AtomicInteger reads = new AtomicInteger();

    ScriptedLag(long... bytes) {
      this.bytes = bytes;
    }

    @Override
    public WalLag read() {
      int index = Math.min(reads.getAndIncrement(), bytes.length - 1);
      return new WalLag(bytes[index], 0);
    }
  }

  @BeforeEach
  void captureLogs() {
    Logger logger = (Logger) LoggerFactory.getLogger(WalLagPacer.class);
    loggerLevel = logger.getLevel();
    logger.setLevel(Level.INFO);
    logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    Logger logger = (Logger) LoggerFactory.getLogger(WalLagPacer.class);
    logger.detachAppender(logs);
    logger.setLevel(loggerLevel);
    Thread.interrupted();
  }

  private static WalLagPacer pacer(LagSource source, VirtualClock clock, Duration warnAfter) {
    return new WalLagPacer("injects_statuses", source, BOUND, warnAfter, clock, () -> true);
  }

  private static WalLagPacer pacer(LagSource source, VirtualClock clock, ConnectionCheck check) {
    return new WalLagPacer("injects_statuses", source, BOUND, WARN_AFTER, clock, check);
  }

  private List<ILoggingEvent> logged(Level level) {
    return logs.list.stream().filter(event -> event.getLevel() == level).toList();
  }

  @Nested
  @DisplayName("Within the bound")
  class WithinTheBound {

    @Test
    @DisplayName("A lag at or below the bound returns at once, without a sleep")
    void given_lagWithinTheBound_should_returnAtOnce() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      ScriptedLag lag = new ScriptedLag(BOUND);

      // Act
      pacer(lag, clock, WARN_AFTER).await();

      // Assert
      assertThat(lag.reads).hasValue(1);
      assertThat(clock.sleeps).isEmpty();
      assertThat(logs.list).isEmpty();
    }
  }

  @Nested
  @DisplayName("Above the bound")
  class AboveTheBound {

    @Test
    @DisplayName("It waits, polling each second, until the lag falls to the bound")
    void given_lagAboveTheBound_should_waitUntilItFalls() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      ScriptedLag lag = new ScriptedLag(5 * BOUND, 3 * BOUND, BOUND + 1, BOUND);

      // Act
      pacer(lag, clock, WARN_AFTER).await();

      // Assert: three reads above the bound, three one-second sleeps, then the read below it
      assertThat(lag.reads).hasValue(4);
      assertThat(clock.sleeps)
          .containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("It logs one line a minute while it waits")
    void given_longWait_should_logOneLinePerMinute() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      long[] script = new long[151];
      java.util.Arrays.fill(script, 150, 151, 0);
      java.util.Arrays.fill(script, 0, 150, 2 * BOUND);
      ScriptedLag lag = new ScriptedLag(script);

      // Act: 150 s above the bound
      pacer(lag, clock, WARN_AFTER).await();

      // Assert: at 0 s, 60 s and 120 s
      assertThat(logged(Level.INFO)).hasSize(3);
      assertThat(logged(Level.INFO).get(0).getFormattedMessage())
          .contains("injects_statuses", "waiting for WAL archiving or replicas");
    }

    @Test
    @DisplayName(
        "Past the warning threshold it holds, warning once a minute, until the lag falls to the"
            + " bound")
    void given_waitPastTheWarningThreshold_should_holdAndWarnEachMinute() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      long[] script = new long[201];
      java.util.Arrays.fill(script, 0, 200, 10 * BOUND);
      script[200] = BOUND;
      ScriptedLag lag = new ScriptedLag(script);
      WalLagPacer pacer = pacer(lag, clock, Duration.ofSeconds(60));

      // Act: 200 s above the bound, then a lag at the bound, then a second call
      pacer.await();
      int readsAfterTheWait = lag.reads.get();
      pacer.await();

      // Assert: the wait never gives up; INFO at 0 s, WARN at 60 s, 120 s and 180 s
      assertThat(clock.sleeps).hasSize(200);
      assertThat(logged(Level.INFO)).hasSize(1);
      assertThat(logged(Level.WARN)).hasSize(3);
      assertThat(logged(Level.WARN).get(0).getFormattedMessage())
          .contains("injects_statuses", "waited 60 s", "holds");
      assertThat(lag.reads).hasValue(readsAfterTheWait + 1);
    }

    @Test
    @DisplayName("A thread interrupted during the wait stops the migration")
    void given_interruptedWait_should_throwAndKeepTheInterruptFlag() {
      // Arrange
      Clock interrupting =
          new Clock() {
            @Override
            public long nanoTime() {
              return 0;
            }

            @Override
            public void sleep(Duration duration) throws InterruptedException {
              throw new InterruptedException();
            }
          };
      WalLagPacer pacer =
          new WalLagPacer(
              "injects_statuses",
              new ScriptedLag(2 * BOUND),
              BOUND,
              WARN_AFTER,
              interrupting,
              () -> true);

      // Act + Assert
      assertThatThrownBy(pacer::await)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("injects_statuses");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }
  }

  @Nested
  @DisplayName("A lag that cannot be read")
  class UnreadableLag {

    @Test
    @DisplayName(
        "A failed read holds the migration, retrying each second and warning once a minute,"
            + " until a read succeeds")
    void given_failedRead_should_holdAndRetryUntilARead() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource failingThreeTimes =
          () -> {
            if (reads.incrementAndGet() <= 3) {
              throw new SQLException("connection reset", "08006");
            }
            return new WalLag(BOUND / 2, 0);
          };
      WalLagPacer pacer = pacer(failingThreeTimes, clock, WARN_AFTER);

      // Act
      pacer.await();
      pacer.await();

      // Assert: three failed reads, three sleeps, one warning; the second call reads again
      assertThat(reads).hasValue(5);
      assertThat(clock.sleeps).hasSize(3);
      assertThat(logged(Level.WARN)).hasSize(1);
      assertThat(logged(Level.WARN).get(0).getFormattedMessage())
          .contains("injects_statuses", "connection reset", "holds");
    }

    @Test
    @DisplayName("A read that fails for over a minute warns once a minute")
    void given_failedReadForMinutes_should_warnEachMinute() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource failing =
          () -> {
            if (reads.incrementAndGet() <= 150) {
              throw new SQLException("connection reset", "08006");
            }
            return new WalLag(0, 0);
          };

      // Act
      pacer(failing, clock, WARN_AFTER).await();

      // Assert: at 0 s, 60 s and 120 s
      assertThat(clock.sleeps).hasSize(150);
      assertThat(logged(Level.WARN)).hasSize(3);
    }

    @Test
    @DisplayName(
        "A failed read of the first WAL file of the run holds the migration until it reads, then"
            + " the run measures from that file")
    void given_failedStartFileRead_should_holdUntilItReads() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      AtomicInteger startFileReads = new AtomicInteger();
      List<String> filesMeasuredFrom = new ArrayList<>();
      LagSource source =
          WalLagPacer.runLagSource(
              () -> {
                if (startFileReads.incrementAndGet() <= 2) {
                  throw new SQLException("connection reset", "08006");
                }
                return "0000000100000000000000AA";
              },
              startWalFile -> {
                filesMeasuredFrom.add(startWalFile);
                return new WalLag(0, 0);
              });
      WalLagPacer pacer = pacer(source, clock, WARN_AFTER);

      // Act
      pacer.await();
      pacer.await();

      // Assert: two failed reads held the run; the file read once is the one of every lag read
      assertThat(clock.sleeps).hasSize(2);
      assertThat(startFileReads).hasValue(3);
      assertThat(filesMeasuredFrom)
          .containsExactly("0000000100000000000000AA", "0000000100000000000000AA");
    }

    @Test
    @DisplayName(
        "A read refused for good (privilege, unknown function) stops the migration at once")
    void given_permanentReadError_should_stopTheMigration() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      LagSource refused =
          () -> {
            throw new SQLException("permission denied for function pg_walfile_name", "42501");
          };
      WalLagPacer pacer = pacer(refused, clock, WARN_AFTER);

      // Act + Assert
      assertThatThrownBy(pacer::await)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("injects_statuses")
          .hasMessageContaining("42501")
          .hasMessageContaining("permission denied");
      assertThat(clock.sleeps).isEmpty();
    }
  }

  @Nested
  @DisplayName("A dead connection")
  class DeadConnection {

    private final LagSource connectionLost =
        () -> {
          throw new SQLException("This connection has been closed.", "08003");
        };

    @Test
    @DisplayName(
        "A connection error on a connection that reports itself invalid stops the migration after"
            + " the grace")
    void given_connectionErrorOnADeadConnection_should_stopAfterTheGrace() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      WalLagPacer pacer = pacer(connectionLost, clock, () -> false);

      // Act + Assert
      assertThatThrownBy(pacer::await)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("injects_statuses")
          .hasMessageContaining("08003");
      assertThat(clock.sleeps).hasSize((int) WalLagPacer.DEAD_CONNECTION_GRACE.toSeconds());
    }

    @Test
    @DisplayName("A read that succeeds within the grace returns normally and ends the grace")
    void given_connectionBackWithinTheGrace_should_returnNormally() {
      // Arrange: ten failed reads on a dead connection, then a read below the bound
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource recovering =
          () -> {
            if (reads.incrementAndGet() <= 10) {
              throw new SQLException("connection reset", "08006");
            }
            return new WalLag(BOUND / 2, 0);
          };
      WalLagPacer pacer = pacer(recovering, clock, () -> false);

      // Act
      pacer.await();

      // Assert
      assertThat(clock.sleeps).hasSize(10);
    }

    @Test
    @DisplayName("A recovery resets the grace: the next outage gets a whole grace again")
    void given_twoOutagesApart_should_graceEachOne() {
      // Arrange: 20 s down, one good read, then down for good
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource flapping =
          () -> {
            int read = reads.incrementAndGet();
            if (read == 21) {
              return new WalLag(2 * BOUND, 0);
            }
            throw new SQLException("connection reset", "08006");
          };
      WalLagPacer pacer = pacer(flapping, clock, () -> false);

      // Act + Assert: 20 s + the above-bound sleep + a whole grace, not 30 s in all
      assertThatThrownBy(pacer::await).isInstanceOf(IllegalStateException.class);
      assertThat(clock.sleeps)
          .hasSize(20 + 1 + (int) WalLagPacer.DEAD_CONNECTION_GRACE.toSeconds());
    }

    @Test
    @DisplayName("A connection error on a connection that is still valid keeps holding")
    void given_connectionErrorOnAValidConnection_should_keepHolding() {
      // Arrange: 100 s of errors, well past the grace
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource failing =
          () -> {
            if (reads.incrementAndGet() <= 100) {
              throw new SQLException("connection reset", "08006");
            }
            return new WalLag(0, 0);
          };

      // Act
      pacer(failing, clock, () -> true).await();

      // Assert
      assertThat(clock.sleeps).hasSize(100);
    }

    @Test
    @DisplayName("Another transient error keeps holding without asking the connection")
    void given_otherTransientError_should_keepHoldingWithoutTheCheck() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      AtomicInteger checks = new AtomicInteger();
      LagSource tooManyConnections =
          () -> {
            if (reads.incrementAndGet() <= 100) {
              throw new SQLException("canceling statement due to statement timeout", "57014");
            }
            return new WalLag(0, 0);
          };

      // Act
      pacer(
              tooManyConnections,
              clock,
              () -> {
                checks.incrementAndGet();
                return false;
              })
          .await();

      // Assert
      assertThat(clock.sleeps).hasSize(100);
      assertThat(checks).hasValue(0);
    }
  }
}

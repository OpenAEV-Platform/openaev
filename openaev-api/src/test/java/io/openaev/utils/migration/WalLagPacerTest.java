package io.openaev.utils.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.utils.migration.WalLagPacer.Clock;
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
  private static final Duration CEILING = Duration.ofMinutes(30);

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

  private static WalLagPacer pacer(LagSource source, VirtualClock clock, Duration ceiling) {
    return new WalLagPacer("injects_statuses", source, BOUND, ceiling, clock);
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
      pacer(lag, clock, CEILING).await();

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
      pacer(lag, clock, CEILING).await();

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
      pacer(lag, clock, CEILING).await();

      // Assert: at 0 s, 60 s and 120 s
      assertThat(logged(Level.INFO)).hasSize(3);
      assertThat(logged(Level.INFO).get(0).getFormattedMessage())
          .contains("injects_statuses", "waiting for WAL archiving or replicas");
    }

    @Test
    @DisplayName(
        "A wait past the ceiling warns once and the pacer reads no lag for the rest of the run")
    void given_waitPastTheCeiling_should_stopForTheRestOfTheRun() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      ScriptedLag lag = new ScriptedLag(10 * BOUND);
      WalLagPacer pacer = pacer(lag, clock, Duration.ofSeconds(5));

      // Act
      pacer.await();
      int readsAtTheCeiling = lag.reads.get();
      pacer.await();

      // Assert
      assertThat(clock.sleeps).hasSize(5);
      assertThat(logged(Level.WARN)).hasSize(1);
      assertThat(logged(Level.WARN).get(0).getFormattedMessage())
          .contains("waited 5 s", "pacing on the fixed pause alone");
      assertThat(lag.reads).hasValue(readsAtTheCeiling);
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
              "injects_statuses", new ScriptedLag(2 * BOUND), BOUND, CEILING, interrupting);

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
    @DisplayName("A failed read warns once and the pacer reads no lag for the rest of the run")
    void given_failedRead_should_warnAndStopForTheRestOfTheRun() {
      // Arrange
      VirtualClock clock = new VirtualClock();
      AtomicInteger reads = new AtomicInteger();
      LagSource failing =
          () -> {
            reads.incrementAndGet();
            throw new SQLException("permission denied for view pg_stat_replication");
          };
      WalLagPacer pacer = pacer(failing, clock, CEILING);

      // Act
      pacer.await();
      pacer.await();

      // Assert
      assertThat(reads).hasValue(1);
      assertThat(clock.sleeps).isEmpty();
      assertThat(logged(Level.WARN)).hasSize(1);
      assertThat(logged(Level.WARN).get(0).getFormattedMessage())
          .contains("injects_statuses", "permission denied");
    }
  }
}

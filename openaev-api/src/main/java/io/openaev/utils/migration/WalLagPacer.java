package io.openaev.utils.migration;

import io.openaev.annotation.AllowRawJdbc;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;

/**
 * Holds a batched data migration while WAL archiving, a replica or an active slot is more than the
 * bound behind, or while that lag cannot be read (ADR-023). Call {@link #await()} before the first
 * batch, after each committed batch and after the last pass.
 *
 * <p>Logs once a minute while it holds, as a warning past {@link #DEFAULT_WARN_AFTER}.
 */
@AllowRawJdbc(
    reason =
        "reads the WAL position, pg_stat_archiver, pg_stat_replication and pg_replication_slots only;"
            + " no tenant row is accessed")
@Slf4j
public final class WalLagPacer {

  /** The lag above which {@link #await()} waits: 1 GiB. */
  public static final long DEFAULT_BOUND_BYTES = 1_024L * 1_024 * 1_024;

  /** The wait of one {@link #await()} call after which each log line is a warning. */
  public static final Duration DEFAULT_WARN_AFTER = Duration.ofMinutes(5);

  static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
  static final Duration LOG_INTERVAL = Duration.ofMinutes(1);

  /** How long a dead connection is tolerated before the migration stops. */
  static final Duration DEAD_CONNECTION_GRACE = Duration.ofSeconds(30);

  private static final Duration CONNECTION_CHECK_TIMEOUT = Duration.ofSeconds(5);
  private static final long MEGABYTE = 1_024L * 1_024;

  /**
   * The largest lag in bytes (replicas, active slots, archiver), then the replicas whose position
   * the role cannot read. The archiver lag counts from its failed segment, else its last archived
   * one, else the first file of the run (the parameter).
   */
  static final String WAL_LAG_QUERY =
      "SELECT MAX(lag),"
          + " (SELECT CASE WHEN count(replay_lsn) = 0 THEN count(*) ELSE 0 END"
          + " FROM pg_stat_replication)"
          + " FROM ("
          + " SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) AS lag"
          + " FROM pg_stat_replication"
          + " UNION ALL"
          + " SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn) AS lag"
          + " FROM pg_replication_slots WHERE active AND restart_lsn IS NOT NULL"
          + " UNION ALL"
          + " SELECT ((('x' || substr(cur, 9, 8))::bit(32)::bigint"
          + " - ('x' || substr(done, 9, 8))::bit(32)::bigint) * (4294967296 / seg)"
          + " + ('x' || substr(cur, 17, 8))::bit(32)::bigint"
          + " - ('x' || substr(done, 17, 8))::bit(32)::bigint) * seg AS lag"
          + " FROM (SELECT pg_walfile_name(pg_current_wal_lsn()) AS cur,"
          + " COALESCE(CASE WHEN last_failed_wal ~ '^[0-9A-F]{24}$'"
          + " AND last_failed_time > COALESCE(last_archived_time, '-infinity')"
          + " THEN last_failed_wal END,"
          + " CASE WHEN last_archived_wal ~ '^[0-9A-F]{24}$' THEN last_archived_wal END,"
          + " ?) AS done,"
          + " pg_size_bytes(current_setting('wal_segment_size')) AS seg"
          + " FROM pg_stat_archiver WHERE current_setting('archive_mode') <> 'off') archiver"
          + " WHERE done ~ '^[0-9A-F]{24}$') lags";

  /** The WAL lag in bytes, and the replicas whose replay position the role cannot read. */
  public record WalLag(long bytes, long replicasWithoutPosition) {}

  /** Where the lag comes from: the server in a run, a fake in a test. */
  @FunctionalInterface
  interface LagSource {
    WalLag read() throws SQLException;
  }

  /** Time, so a test runs a wait of minutes in no time. */
  interface Clock {
    long nanoTime();

    void sleep(Duration duration) throws InterruptedException;
  }

  /** Whether the migration's connection still works: the real one asks the driver, a test fakes. */
  @FunctionalInterface
  interface ConnectionCheck {
    boolean isAlive();
  }

  private static final Clock SYSTEM_CLOCK =
      new Clock() {
        @Override
        public long nanoTime() {
          return System.nanoTime();
        }

        @Override
        public void sleep(Duration duration) throws InterruptedException {
          Thread.sleep(duration.toMillis());
        }
      };

  private final String label;
  private final LagSource source;
  private final long boundBytes;
  private final Duration warnAfter;
  private final Clock clock;
  private final ConnectionCheck connectionCheck;

  WalLagPacer(
      String label,
      LagSource source,
      long boundBytes,
      Duration warnAfter,
      Clock clock,
      ConnectionCheck connectionCheck) {
    this.label = label;
    this.source = source;
    this.boundBytes = boundBytes;
    this.warnAfter = warnAfter;
    this.clock = clock;
    this.connectionCheck = connectionCheck;
  }

  /**
   * Starts the pacing of a run, with {@link #DEFAULT_BOUND_BYTES} and {@link #DEFAULT_WARN_AFTER}.
   *
   * @param connection the migration's connection, in or outside autocommit; used for every lag
   *     read, never for a write
   * @param label what the log lines name, for example the table
   */
  public static WalLagPacer start(Connection connection, String label) {
    return start(connection, label, DEFAULT_BOUND_BYTES, DEFAULT_WARN_AFTER);
  }

  /** As {@link #start(Connection, String)}, with the bound and the warning threshold. */
  public static WalLagPacer start(
      Connection connection, String label, long boundBytes, Duration warnAfter) {
    LagSource run =
        runLagSource(
            () -> currentWalFile(connection), startWalFile -> readLag(connection, startWalFile));
    boolean[] replicasLogged = {false};
    LagSource source =
        () -> {
          WalLag lag = run.read();
          if (lag.replicasWithoutPosition() > 0 && !replicasLogged[0]) {
            replicasLogged[0] = true;
            log.warn(
                "{}: cannot read the replay position of {} replica(s) in pg_stat_replication: the"
                    + " role needs pg_read_all_stats or pg_monitor. The pacer sees the replicas"
                    + " with an active replication slot alone",
                label,
                lag.replicasWithoutPosition());
          }
          return lag;
        };
    return new WalLagPacer(
        label, source, boundBytes, warnAfter, SYSTEM_CLOCK, () -> isAlive(connection));
  }

  /** Whether the connection answers; a connection that cannot even be asked is dead. */
  static boolean isAlive(Connection connection) {
    try {
      return connection.isValid((int) CONNECTION_CHECK_TIMEOUT.toSeconds());
    } catch (SQLException e) {
      return false;
    }
  }

  /** Reads a value from the server. */
  @FunctionalInterface
  interface SqlSupplier<T> {
    T get() throws SQLException;
  }

  /** Reads the lag counted from the first WAL file of the run. */
  @FunctionalInterface
  interface LagReader {
    WalLag read(String startWalFile) throws SQLException;
  }

  /** Reads the first WAL file of the run once, then the lag from it; a failed read holds. */
  static LagSource runLagSource(SqlSupplier<String> startWalFile, LagReader reader) {
    String[] start = {null};
    return () -> {
      if (start[0] == null) {
        start[0] = startWalFile.get();
      }
      return reader.read(start[0]);
    };
  }

  /**
   * Waits until the lag is within the bound; an unreadable lag counts as above it. Call it after a
   * commit.
   *
   * @throws IllegalStateException when the thread is interrupted while it waits, when the read is
   *     refused for good (privilege, unknown function), or when the connection has been dead for
   *     {@link #DEAD_CONNECTION_GRACE} (a failover): the run resumes from the rows it has not
   *     converted yet on a new connection
   */
  public void await() {
    long waitStartedAt = clock.nanoTime();
    long nextLogAt = waitStartedAt;
    long deadSince = 0;
    boolean dead = false;
    while (true) {
      long now = clock.nanoTime();
      boolean logNow = now - nextLogAt >= 0;
      if (logNow) {
        nextLogAt = now + LOG_INTERVAL.toNanos();
      }
      try {
        long lag = source.read().bytes();
        dead = false;
        if (lag <= boundBytes) {
          return;
        }
        if (logNow) {
          logWait(Duration.ofNanos(now - waitStartedAt), lag);
        }
      } catch (SQLException e) {
        if (isPermanent(e)) {
          throw new IllegalStateException(
              label
                  + ": cannot read the WAL lag ("
                  + e.getSQLState()
                  + "): "
                  + e.getMessage()
                  + ". Grant the role pg_monitor, then restart",
              e);
        }
        if (isConnectionError(e) && !connectionCheck.isAlive()) {
          if (!dead) {
            dead = true;
            deadSince = now;
          }
          if (now - deadSince >= DEAD_CONNECTION_GRACE.toNanos()) {
            throw new IllegalStateException(
                label
                    + ": the connection is dead ("
                    + e.getSQLState()
                    + "): "
                    + e.getMessage()
                    + ". Stopping: the run resumes on a new connection",
                e);
          }
        } else {
          dead = false;
        }
        if (logNow) {
          log.warn(
              "{}: cannot read pg_stat_archiver / pg_stat_replication / pg_replication_slots, the"
                  + " migration holds and retries each second: {}",
              label,
              e.getMessage());
        }
      }
      sleep();
    }
  }

  private void logWait(Duration waited, long lag) {
    if (waited.compareTo(warnAfter) < 0) {
      log.info(
          "{}: waiting for WAL archiving or replicas, {} MB behind (bound {} MB)",
          label,
          lag / MEGABYTE,
          boundBytes / MEGABYTE);
      return;
    }
    log.warn(
        "{}: waited {} s for WAL archiving or replicas, {} MB behind (bound {} MB); the migration"
            + " holds until the lag falls. Check pg_stat_archiver (failed_count, last_failed_wal),"
            + " the replicas in pg_stat_replication and the slots in pg_replication_slots",
        label,
        waited.toSeconds(),
        lag / MEGABYTE,
        boundBytes / MEGABYTE);
  }

  /**
   * A refused privilege, an unknown function or an unsupported feature: a retry changes nothing.
   */
  private static boolean isPermanent(SQLException e) {
    String state = e.getSQLState();
    return state != null && (state.startsWith("42") || state.startsWith("0A"));
  }

  /** A connection exception: the server went away, as in a failover (class 08). */
  private static boolean isConnectionError(SQLException e) {
    String state = e.getSQLState();
    return state != null && state.startsWith("08");
  }

  private void sleep() {
    try {
      clock.sleep(POLL_INTERVAL);
    } catch (InterruptedException e) {
      // Stop here: a migration resumes from the rows it has not converted yet
      Thread.currentThread().interrupt();
      throw new IllegalStateException(label + " migration interrupted while it waited for WAL", e);
    }
  }

  /** Reads the lag, then ends the read's transaction when the connection is in one. */
  private static WalLag readLag(Connection connection, String startWalFile) throws SQLException {
    try {
      return walLag(connection, startWalFile);
    } finally {
      endTransaction(connection);
    }
  }

  static WalLag walLag(Connection connection, String startWalFile) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(WAL_LAG_QUERY)) {
      statement.setString(1, startWalFile);
      try (ResultSet result = statement.executeQuery()) {
        result.next();
        long lag = result.getLong(1);
        if (result.wasNull()) {
          lag = 0;
        }
        return new WalLag(lag, result.getLong(2));
      }
    }
  }

  private static String currentWalFile(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("SELECT pg_walfile_name(pg_current_wal_lsn())")) {
      result.next();
      return result.getString(1);
    } finally {
      endTransaction(connection);
    }
  }

  /** Nothing to end in autocommit mode: each statement is its own transaction. */
  private static void endTransaction(Connection connection) throws SQLException {
    if (!connection.getAutoCommit()) {
      connection.rollback();
    }
  }
}

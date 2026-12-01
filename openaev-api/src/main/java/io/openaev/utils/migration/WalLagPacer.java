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
 * Waits, between the batches of a large-table data migration, while WAL archiving or a replica is
 * too far behind (ADR-023, {@code migration.instructions.md} rule 5). A batch loop that only pauses
 * for a fixed time writes WAL faster than a slow archiver or replica drains it, and the WAL fills
 * the disk of the primary.
 *
 * <p>One pacer per run: create it with {@link #start(Connection, String)} before the first batch,
 * then call {@link #await()} after each committed batch and after the last pass. It holds no write
 * of its own: with a connection outside autocommit, each lag read ends in a rollback, because
 * PostgreSQL serves {@code pg_stat_archiver} from a snapshot held until the end of the transaction.
 *
 * <p>The lag is the largest of three measures, in bytes: the replay position of each replica in
 * {@code pg_stat_replication}, the restart position of each active replication slot, and the
 * archiver, from WAL file names, counted from the first file of the run while no WAL segment is
 * archived yet. Inactive slots, and the archiver when {@code archive_mode} is off, are left out:
 * they never catch up, so nothing is counted when archiving is off and there is no replica. {@code
 * pg_stat_replication} shows the replay position of another role's replica only to a role with
 * {@code pg_read_all_stats} or {@code pg_monitor}; the pacer logs once how many replicas it cannot
 * read.
 *
 * <p>The pacer never lets a batch run while the lag is above the bound or unknown: a stuck archiver
 * (object storage out of reach, for example) holds the migration, which is safer than a full disk.
 *
 * <ul>
 *   <li>A wait logs one line a minute; past {@link #DEFAULT_WARN_AFTER} the line is a warning that
 *       asks the operator to check the archiver, the replicas and the replication slots.
 *   <li>A lag that cannot be read holds the migration as well: the pacer retries each second and
 *       warns once a minute.
 * </ul>
 *
 * <p>A hold that lasts outlives the startup probe of an orchestrator, which restarts the
 * application; a batched migration then resumes from the rows it has not converted yet.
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
  private static final long MEGABYTE = 1_024L * 1_024;

  /**
   * The WAL not yet archived or replayed, in bytes, then the number of replicas whose replay
   * position the role cannot read (0 when it reads at least one). The parameter is the first WAL
   * file of the run.
   *
   * <p>The archiver lag counts from the segment it fails on when its last attempt failed: that
   * segment is the oldest one not archived, and it survives a restart of the application. It counts
   * from the last archived segment otherwise, and from the first file of the run while no segment
   * is archived or failed yet. Counting from the failed segment leaves that one segment out, well
   * below the bound.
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

  WalLagPacer(String label, LagSource source, long boundBytes, Duration warnAfter, Clock clock) {
    this.label = label;
    this.source = source;
    this.boundBytes = boundBytes;
    this.warnAfter = warnAfter;
    this.clock = clock;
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

  /**
   * As {@link #start(Connection, String)}, with the bound and the wait after which each log line is
   * a warning.
   */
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
    return new WalLagPacer(label, source, boundBytes, warnAfter, SYSTEM_CLOCK);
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

  /**
   * The lag of a run. The first read that succeeds reads the first WAL file of the run, then each
   * read counts from it. A failed read of that file fails the lag read, so {@link #await()} holds
   * and retries.
   */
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
   * Returns at once when the lag is within the bound; otherwise waits, polling each second, until
   * the lag falls to the bound. A lag that cannot be read counts as above the bound. Call it
   * outside a write: after a commit.
   *
   * @throws IllegalStateException when the thread is interrupted while it waits
   */
  public void await() {
    long waitStartedAt = clock.nanoTime();
    long nextLogAt = waitStartedAt;
    while (true) {
      long now = clock.nanoTime();
      boolean logNow = now - nextLogAt >= 0;
      if (logNow) {
        nextLogAt = now + LOG_INTERVAL.toNanos();
      }
      try {
        long lag = source.read().bytes();
        if (lag <= boundBytes) {
          return;
        }
        if (logNow) {
          logWait(Duration.ofNanos(now - waitStartedAt), lag);
        }
      } catch (SQLException e) {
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

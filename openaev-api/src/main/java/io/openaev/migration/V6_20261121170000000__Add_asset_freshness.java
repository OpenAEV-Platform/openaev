package io.openaev.migration;

import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Asset freshness: when an asset was last observed and by what source. Staleness is not stored (it
 * is the STALE value of asset_status, read from this stamp and the tenant threshold). Existing
 * assets take the most recent heartbeat of their agents as their last observation when they have
 * one; additive, no event.
 *
 * <p>{@code assets} grows with use and carries many indexes, so the backfill follows ADR-023:
 * ranges of pages in physical order, one commit per range, {@link WalLagPacer} before the first
 * range and after each, a short {@code lock_timeout} with retry, then a final pass for the rows
 * that moved while the walk ran. Every step is guarded by {@code asset_last_seen IS NULL}, so an
 * interrupted run finishes on the next start. The index is built after the backfill and {@code
 * CONCURRENTLY}: the update then maintains no index on the new column, and writes go on during the
 * build. Neither can run in a transaction, hence {@link #canExecuteInTransaction()}. An interrupted
 * concurrent build leaves an invalid index, which {@code IF NOT EXISTS} would keep: it is dropped
 * and built again.
 */
@Slf4j
@Component
public class V6_20261121170000000__Add_asset_freshness extends BaseJavaMigration {

  public static final String TABLE = "assets";
  public static final String INDEX = "idx_assets_tenant_last_seen";

  static final int TARGET_ROWS_PER_BATCH = 10_000;
  static final long UNKNOWN_DENSITY_PAGES_PER_BATCH = 100;
  static final int PAUSE_MILLIS = 200;
  static final String LOCK_TIMEOUT = "5s";
  static final int LOCK_RETRY_MILLIS = 5_000;
  private static final String LOCK_NOT_AVAILABLE = "55P03";
  private static final Duration LOG_INTERVAL = Duration.ofMinutes(1);

  /**
   * Stamps the unstamped assets {@code %s} selects with the latest heartbeat of their agents. Only
   * the agents of the selected assets are aggregated, so a range reads its own agents, not all of
   * them.
   */
  private static final String FILL =
      "UPDATE "
          + TABLE
          + " a SET asset_last_seen = s.last_seen, asset_last_seen_source = 'agent'"
          + " FROM (SELECT agent_asset, max(agent_last_seen) AS last_seen FROM agents"
          + " WHERE agent_last_seen IS NOT NULL AND agent_asset IN"
          + " (SELECT r.asset_id FROM "
          + TABLE
          + " r WHERE %s AND r.asset_last_seen IS NULL)"
          + " GROUP BY agent_asset) s"
          + " WHERE s.agent_asset = a.asset_id AND a.asset_last_seen IS NULL";

  static final String RANGE_FILL = FILL.formatted("r.ctid >= ?::tid AND r.ctid < ?::tid");
  private static final String FINAL_FILL = FILL.formatted("true");

  private final Long pagesPerBatchOverride;
  private final int pauseMillis;
  private final String lockTimeout;
  private final int lockRetryMillis;
  private final Function<Connection, WalLagPacer> pacerFactory;

  public V6_20261121170000000__Add_asset_freshness() {
    this(null, PAUSE_MILLIS, LOCK_TIMEOUT, LOCK_RETRY_MILLIS);
  }

  V6_20261121170000000__Add_asset_freshness(
      Long pagesPerBatchOverride, int pauseMillis, String lockTimeout, int lockRetryMillis) {
    this(
        pagesPerBatchOverride,
        pauseMillis,
        lockTimeout,
        lockRetryMillis,
        connection -> WalLagPacer.start(connection, TABLE));
  }

  V6_20261121170000000__Add_asset_freshness(
      Long pagesPerBatchOverride,
      int pauseMillis,
      String lockTimeout,
      int lockRetryMillis,
      Function<Connection, WalLagPacer> pacerFactory) {
    this.pagesPerBatchOverride = pagesPerBatchOverride;
    this.pauseMillis = pauseMillis;
    this.lockTimeout = lockTimeout;
    this.lockRetryMillis = lockRetryMillis;
    this.pacerFactory = pacerFactory;
  }

  /** {@link #UNKNOWN_DENSITY_PAGES_PER_BATCH} when the table has no statistics yet. */
  static long pagesPerBatch(long estimatedRows, long estimatedPages, int targetRowsPerBatch) {
    if (estimatedRows <= 0 || estimatedPages <= 0) {
      return UNKNOWN_DENSITY_PAGES_PER_BATCH;
    }
    double rowsPerPage = (double) estimatedRows / estimatedPages;
    long pages = Math.round(targetRowsPerBatch / Math.max(rowsPerPage, 1.0));
    return Math.max(1, pages);
  }

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    migrate(context.getConnection());
  }

  /** Puts {@code connection} in autocommit mode: each range commits on its own. */
  void migrate(Connection connection) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement statement = connection.createStatement()) {
      // A constant of this class, never input.
      statement.execute("SET lock_timeout = '" + lockTimeout + "'");
    }
    try {
      addColumns(connection);
      WalLagPacer pacer = pacerFactory.apply(connection);
      // A restart lands here: no write until the WAL left by the last run is archived or replayed
      pacer.await();
      long written = walk(connection, pacer);
      try (PreparedStatement update = connection.prepareStatement(FINAL_FILL)) {
        written += updateWithLockRetry(update, "the final pass");
      }
      pacer.await();
      log.info("{}: last seen filled on {} asset(s)", TABLE, written);
      buildIndex(connection);
    } finally {
      try (Statement statement = connection.createStatement()) {
        statement.execute("RESET lock_timeout");
      }
    }
  }

  /**
   * An {@code ALTER TABLE} queues for an exclusive lock even when the column exists, so it is not
   * sent on a rerun.
   */
  private void addColumns(Connection connection) throws SQLException {
    if (!hasColumn(connection, "asset_last_seen")) {
      withLockRetry(
          "adding asset_last_seen",
          () -> {
            try (Statement statement = connection.createStatement()) {
              statement.execute(
                  "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS asset_last_seen TIMESTAMPTZ");
            }
            return 0L;
          });
    }
    if (!hasColumn(connection, "asset_last_seen_source")) {
      withLockRetry(
          "adding asset_last_seen_source",
          () -> {
            try (Statement statement = connection.createStatement()) {
              statement.execute(
                  "ALTER TABLE "
                      + TABLE
                      + " ADD COLUMN IF NOT EXISTS asset_last_seen_source VARCHAR(255)");
            }
            return 0L;
          });
    }
  }

  private static boolean hasColumn(Connection connection, String column) throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()"
                + " AND table_name = ? AND column_name = ?")) {
      query.setString(1, TABLE);
      query.setString(2, column);
      try (ResultSet row = query.executeQuery()) {
        return row.next();
      }
    }
  }

  private long walk(Connection connection, WalLagPacer pacer) throws SQLException {
    TableSize size = tableSize(connection);
    long pagesPerBatch =
        Math.max(
            1,
            pagesPerBatchOverride != null
                ? pagesPerBatchOverride
                : pagesPerBatch(
                    size.estimatedRows(), size.estimatedPages(), TARGET_ROWS_PER_BATCH));
    log.info(
        "{}: {} page(s) on disk, about {} row(s), {} page(s) per batch",
        TABLE,
        size.pages(),
        size.estimatedRows(),
        pagesPerBatch);
    long total = 0;
    long startedAt = System.nanoTime();
    long nextLogAt = startedAt + LOG_INTERVAL.toNanos();
    try (PreparedStatement update = connection.prepareStatement(RANGE_FILL)) {
      for (long page = 0; page < size.pages(); page += pagesPerBatch) {
        update.setString(1, tid(page));
        update.setString(2, tid(page + pagesPerBatch));
        total += updateWithLockRetry(update, "page " + page);
        if (System.nanoTime() - nextLogAt >= 0) {
          log.info(
              "{}: page {} of {} walked, {} row(s) filled",
              TABLE,
              Math.min(page + pagesPerBatch, size.pages()),
              size.pages(),
              total);
          nextLogAt = System.nanoTime() + LOG_INTERVAL.toNanos();
        }
        sleep(pauseMillis);
        pacer.await();
      }
    }
    log.info(
        "{}: {} row(s) filled by the walk, {} s",
        TABLE,
        total,
        Duration.ofNanos(System.nanoTime() - startedAt).toSeconds());
    return total;
  }

  /** Waiting for a lock or for the transactions an index build must outlast can time out. */
  private void buildIndex(Connection connection) throws SQLException {
    withLockRetry(
        "building " + INDEX,
        () -> {
          try (Statement statement = connection.createStatement()) {
            // A timed-out attempt leaves an invalid index: rebuild it
            if (isInvalid(connection)) {
              statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + INDEX);
            }
            statement.execute(
                "CREATE INDEX CONCURRENTLY IF NOT EXISTS "
                    + INDEX
                    + " ON "
                    + TABLE
                    + " (tenant_id, asset_last_seen)");
          }
          return 0L;
        });
  }

  private static boolean isInvalid(Connection connection) throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT NOT i.indisvalid FROM pg_index i"
                + " JOIN pg_class c ON c.oid = i.indexrelid WHERE c.relname = ?")) {
      query.setString(1, INDEX);
      try (ResultSet row = query.executeQuery()) {
        return row.next() && row.getBoolean(1);
      }
    }
  }

  @FunctionalInterface
  private interface SqlWork {
    long run() throws SQLException;
  }

  /**
   * Runs {@code work} again each time it times out on a lock another transaction holds: a waiting
   * lock request makes the next session on that table wait behind it.
   */
  private long withLockRetry(String what, SqlWork work) throws SQLException {
    while (true) {
      try {
        return work.run();
      } catch (SQLException e) {
        if (!LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
          throw e;
        }
        log.info("{}: {} waits for a lock another transaction holds, retrying", TABLE, what);
        sleep(lockRetryMillis);
      }
    }
  }

  private long updateWithLockRetry(PreparedStatement update, String what) throws SQLException {
    return withLockRetry(what, update::executeUpdate);
  }

  private static String tid(long page) {
    return "(" + page + ",0)";
  }

  /**
   * {@code pages} is the size on disk and bounds the walk; the estimates only give the row density.
   */
  private record TableSize(long pages, long estimatedRows, long estimatedPages) {}

  private static TableSize tableSize(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT pg_relation_size(oid) / current_setting('block_size')::bigint,"
                    + " reltuples::bigint, relpages::bigint FROM pg_class WHERE oid = '"
                    + TABLE
                    + "'::regclass")) {
      result.next();
      return new TableSize(result.getLong(1), result.getLong(2), result.getLong(3));
    }
  }

  private void sleep(long millis) {
    if (millis <= 0) {
      return;
    }
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      // Stop here: the next start resumes from the assets left unstamped.
      Thread.currentThread().interrupt();
      throw new IllegalStateException(TABLE + " freshness backfill interrupted", e);
    }
  }
}

package io.openaev.migration;

import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Turns the marking columns of the chained runs from {@code text[]} into {@code jsonb} paths
 * (ADR-027): {@code attackpath_execution.marking_levels}, {@code attackpath_finding.marking_levels}
 * and {@code workflow_state_entries.chaining_marking_ids}. A stored marking becomes its only path,
 * so it reads the same: {@code {TLP:4}} becomes {@code [["TLP:4"]]}. An empty or {@code NULL} array
 * becomes {@code NULL}, unmarked. Only the rows of simulations run with the MARKING feature since
 * the columns exist hold a value; the others stay {@code NULL}.
 *
 * <p>The three tables grow with use, so the column is not retyped in place (a full rewrite under an
 * exclusive lock). Per ADR-023:
 *
 * <ol>
 *   <li>for each table, a {@code jsonb} column is added next to the old one, with a trigger that
 *       fills it on every insert or update written meanwhile by a node still on the previous
 *       version;
 *   <li>for each table, the existing rows are filled by ranges of pages in physical order, one
 *       commit per range, {@link WalLagPacer} before the first range and after each, then a last
 *       pass for the rows the walk missed;
 *   <li>then, table after table with no walk in between, under a short exclusive lock, the trigger
 *       and the old column are dropped and the new column takes its name: catalog changes only. A
 *       node still on the previous version fails on these columns from then on (ADR-027), so the
 *       three swaps are kept together.
 * </ol>
 *
 * <p>Dropping the old column in the same release is the exception ADR-027 accepts to the
 * deprecation rule: the data moves to the new column, nothing is lost.
 *
 * <p>Every lock request runs under a short {@code lock_timeout} with retry, and so does a range
 * that a concurrent writer deadlocks; a change of the table's definition waits {@value
 * #DDL_LOCK_TIMEOUT} at most, as every later query of the table waits behind it. A lock still
 * refused after {@value #WARN_AFTER_ATTEMPTS} attempts logs the sessions holding the table. Every
 * step is resumable: a table whose column is already {@code jsonb} is skipped, the fill only writes
 * rows still empty, and each change of definition is one transaction, rolled back whatever stops
 * it. Hence {@link #canExecuteInTransaction()}. A run that fails on another error leaves a failed
 * Flyway row, and the next start needs {@code flyway repair} (a hard kill resumes by itself).
 */
@Slf4j
@Component
public class V6_20261217100100000__Convert_chained_run_markings_to_paths extends BaseJavaMigration {

  /** One column to convert, and the temporary column filled before the swap. */
  record MarkingColumn(String table, String column, String pathsColumn) {
    String trigger() {
      return "trg_" + pathsColumn;
    }
  }

  static final List<MarkingColumn> COLUMNS =
      List.of(
          new MarkingColumn("attackpath_execution", "marking_levels", "marking_levels_paths"),
          new MarkingColumn("attackpath_finding", "marking_levels", "marking_levels_paths"),
          new MarkingColumn(
              "workflow_state_entries", "chaining_marking_ids", "chaining_marking_paths"));

  static final int TARGET_ROWS_PER_BATCH = 10_000;
  static final long UNKNOWN_DENSITY_PAGES_PER_BATCH = 100;
  static final String LOCK_TIMEOUT = "5s";
  static final int LOCK_RETRY_MILLIS = 5_000;
  static final String DDL_LOCK_TIMEOUT = "500ms";
  static final int WARN_AFTER_ATTEMPTS = 12;
  private static final Set<String> LOCK_CONFLICTS =
      Set.of(
          "55P03", // lock_not_available: NOWAIT, or lock_timeout expired
          "40P01"); // deadlock_detected
  private static final Duration LOG_INTERVAL = Duration.ofMinutes(1);

  /** The single path of a flat marking, entries sorted and distinct; NULL when it holds none. */
  private static final String TO_PATHS_FUNCTION =
      """
      CREATE OR REPLACE FUNCTION marking_array_to_paths(marking text[])
      RETURNS jsonb
      LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
        SELECT jsonb_build_array(jsonb_agg(DISTINCT t.entry COLLATE "C" ORDER BY t.entry COLLATE "C"))
        FROM unnest(marking) AS t(entry)
        WHERE t.entry <> ''
        HAVING count(*) > 0
      $$;
      """;

  /** Fills {@code %2$s} from {@code %3$s} on the rows of {@code %1$s} that {@code %4$s} selects. */
  private static final String FILL =
      "UPDATE %1$s SET %2$s = marking_array_to_paths(%3$s)"
          + " WHERE %4$s AND %2$s IS NULL AND cardinality(%3$s) > 0";

  private final List<MarkingColumn> columns;
  private final Long pagesPerBatchOverride;
  private final String lockTimeout;
  private final int lockRetryMillis;

  public V6_20261217100100000__Convert_chained_run_markings_to_paths() {
    this(COLUMNS, null, LOCK_TIMEOUT, LOCK_RETRY_MILLIS);
  }

  V6_20261217100100000__Convert_chained_run_markings_to_paths(
      List<MarkingColumn> columns,
      Long pagesPerBatchOverride,
      String lockTimeout,
      int lockRetryMillis) {
    this.columns = columns;
    this.pagesPerBatchOverride = pagesPerBatchOverride;
    this.lockTimeout = lockTimeout;
    this.lockRetryMillis = lockRetryMillis;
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
      statement.execute(TO_PATHS_FUNCTION);
    }
    try {
      List<MarkingColumn> pending = new ArrayList<>();
      for (MarkingColumn marking : columns) {
        // A table already swapped by an earlier run is done.
        if (!"jsonb".equals(udtName(connection, marking.table(), marking.column()))) {
          pending.add(marking);
        }
      }
      for (MarkingColumn marking : pending) {
        addPathsColumn(connection, marking);
        WalLagPacer pacer = WalLagPacer.start(connection, marking.table());
        // A restart lands here: no write until the WAL left by the last run is archived or replayed
        pacer.await();
        long written = walk(connection, marking, pacer);
        try (PreparedStatement update = connection.prepareStatement(fill(marking, "true"))) {
          written += withLockRetry(connection, marking, "the final pass", update::executeUpdate);
        }
        pacer.await();
        log.info("{}: {} marking(s) turned into paths", marking.table(), written);
      }
      for (MarkingColumn marking : pending) {
        swap(connection, marking);
      }
      try (Statement statement = connection.createStatement()) {
        statement.execute("DROP FUNCTION IF EXISTS marking_array_to_paths_trigger()");
        statement.execute("DROP FUNCTION IF EXISTS marking_array_to_paths(text[])");
      }
    } finally {
      try (Statement statement = connection.createStatement()) {
        statement.execute("RESET lock_timeout");
      }
    }
  }

  private static String fill(MarkingColumn marking, String rows) {
    return FILL.formatted(marking.table(), marking.pathsColumn(), marking.column(), rows);
  }

  /**
   * Adds the jsonb column and the trigger that keeps it in step with the old one while the walk
   * runs. The trigger function is shared: it reads the column names from its arguments.
   */
  private void addPathsColumn(Connection connection, MarkingColumn marking) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(
          """
          CREATE OR REPLACE FUNCTION marking_array_to_paths_trigger()
          RETURNS trigger
          LANGUAGE plpgsql AS $$
          DECLARE
            marking jsonb := to_jsonb(NEW) -> TG_ARGV[0];
          BEGIN
            NEW := jsonb_populate_record(NEW, jsonb_build_object(TG_ARGV[1],
              CASE WHEN jsonb_typeof(marking) = 'array'
                THEN marking_array_to_paths(ARRAY(SELECT jsonb_array_elements_text(marking)))
              END));
            RETURN NEW;
          END
          $$;
          """);
    }
    changeDefinition(
        connection,
        marking,
        "adding " + marking.pathsColumn() + " and " + marking.trigger(),
        "ALTER TABLE "
            + marking.table()
            + " ADD COLUMN IF NOT EXISTS "
            + marking.pathsColumn()
            + " jsonb",
        "DROP TRIGGER IF EXISTS " + marking.trigger() + " ON " + marking.table(),
        "CREATE TRIGGER "
            + marking.trigger()
            + " BEFORE INSERT OR UPDATE OF "
            + marking.column()
            + " ON "
            + marking.table()
            + " FOR EACH ROW EXECUTE FUNCTION marking_array_to_paths_trigger('"
            + marking.column()
            + "', '"
            + marking.pathsColumn()
            + "')");
  }

  /** Drops the trigger and the old column, and gives the new one its name. */
  void swap(Connection connection, MarkingColumn marking) throws SQLException {
    changeDefinition(
        connection,
        marking,
        "swapping " + marking.column(),
        "LOCK TABLE " + marking.table() + " IN ACCESS EXCLUSIVE MODE",
        "DROP TRIGGER IF EXISTS " + marking.trigger() + " ON " + marking.table(),
        "ALTER TABLE " + marking.table() + " DROP COLUMN " + marking.column(),
        "ALTER TABLE "
            + marking.table()
            + " RENAME COLUMN "
            + marking.pathsColumn()
            + " TO "
            + marking.column());
  }

  /**
   * Runs {@code statements} in one transaction waiting {@value #DDL_LOCK_TIMEOUT} at most for a
   * lock, retried on a lock conflict. Rolled back whatever stops it: going back to autocommit would
   * otherwise commit a half-done change.
   */
  private void changeDefinition(
      Connection connection, MarkingColumn marking, String what, String... statements)
      throws SQLException {
    withLockRetry(
        connection,
        marking,
        what,
        () -> {
          connection.setAutoCommit(false);
          try (Statement statement = connection.createStatement()) {
            statement.execute("SET LOCAL lock_timeout = '" + DDL_LOCK_TIMEOUT + "'");
            for (String sql : statements) {
              statement.execute(sql);
            }
            connection.commit();
          } catch (Throwable e) {
            try {
              connection.rollback();
            } catch (SQLException rollbackError) {
              e.addSuppressed(rollbackError);
            }
            throw e;
          } finally {
            connection.setAutoCommit(true);
          }
          return 0L;
        });
  }

  /** The column's type name, or {@code null} when it does not exist. */
  private static String udtName(Connection connection, String table, String column)
      throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT udt_name FROM information_schema.columns WHERE table_schema = current_schema()"
                + " AND table_name = ? AND column_name = ?")) {
      query.setString(1, table);
      query.setString(2, column);
      try (ResultSet row = query.executeQuery()) {
        return row.next() ? row.getString(1) : null;
      }
    }
  }

  private long walk(Connection connection, MarkingColumn marking, WalLagPacer pacer)
      throws SQLException {
    TableSize size = tableSize(connection, marking.table());
    long pagesPerBatch =
        Math.max(
            1,
            pagesPerBatchOverride != null
                ? pagesPerBatchOverride
                : pagesPerBatch(
                    size.estimatedRows(), size.estimatedPages(), TARGET_ROWS_PER_BATCH));
    log.info(
        "{}: {} page(s) on disk, about {} row(s), {} page(s) per batch",
        marking.table(),
        size.pages(),
        size.estimatedRows(),
        pagesPerBatch);
    long total = 0;
    long nextLogAt = System.nanoTime() + LOG_INTERVAL.toNanos();
    try (PreparedStatement update =
        connection.prepareStatement(fill(marking, "ctid >= ?::tid AND ctid < ?::tid"))) {
      for (long page = 0; page < size.pages(); page += pagesPerBatch) {
        update.setString(1, tid(page));
        update.setString(2, tid(page + pagesPerBatch));
        total += withLockRetry(connection, marking, "page " + page, update::executeUpdate);
        if (System.nanoTime() - nextLogAt >= 0) {
          log.info(
              "{}: page {} of {} walked, {} row(s) filled",
              marking.table(),
              Math.min(page + pagesPerBatch, size.pages()),
              size.pages(),
              total);
          nextLogAt = System.nanoTime() + LOG_INTERVAL.toNanos();
        }
        pacer.await();
      }
    }
    return total;
  }

  /** {@link #UNKNOWN_DENSITY_PAGES_PER_BATCH} when the table has no statistics yet. */
  static long pagesPerBatch(long estimatedRows, long estimatedPages, int targetRowsPerBatch) {
    if (estimatedRows <= 0 || estimatedPages <= 0) {
      return UNKNOWN_DENSITY_PAGES_PER_BATCH;
    }
    double rowsPerPage = (double) estimatedRows / estimatedPages;
    return Math.max(1, Math.round(targetRowsPerBatch / Math.max(rowsPerPage, 1.0)));
  }

  @FunctionalInterface
  private interface SqlWork {
    long run() throws SQLException;
  }

  /**
   * Runs {@code work} again each time it times out on a lock another transaction holds, or a
   * concurrent writer deadlocks it: a waiting lock request makes the next session on that table
   * wait behind it.
   */
  private long withLockRetry(
      Connection connection, MarkingColumn marking, String what, SqlWork work) throws SQLException {
    for (int attempt = 1; ; attempt++) {
      try {
        return work.run();
      } catch (SQLException e) {
        if (e.getSQLState() == null || !LOCK_CONFLICTS.contains(e.getSQLState())) {
          throw e;
        }
        log.info(
            "{}: {} conflicts with a lock another transaction holds ({}), retrying",
            marking.table(),
            what,
            e.getSQLState());
        if (attempt % WARN_AFTER_ATTEMPTS == 0) {
          logLockHolders(connection, marking.table(), what, attempt);
        }
        sleep(lockRetryMillis);
      }
    }
  }

  /** Names the sessions holding a lock on {@code table}, so whoever runs the upgrade can act. */
  private static void logLockHolders(
      Connection connection, String table, String what, int attempt) {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT a.pid, l.mode, a.application_name, a.state, a.query_start"
                + " FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid"
                + " WHERE l.granted AND l.pid <> pg_backend_pid()"
                + " AND l.relation = to_regclass(?) ORDER BY a.query_start LIMIT 10")) {
      query.setString(1, table);
      List<String> holders = new ArrayList<>();
      try (ResultSet row = query.executeQuery()) {
        while (row.next()) {
          holders.add(
              "pid "
                  + row.getInt(1)
                  + " ("
                  + row.getString(2)
                  + ", "
                  + row.getString(3)
                  + ", "
                  + row.getString(4)
                  + " since "
                  + row.getTimestamp(5)
                  + ")");
        }
      }
      log.warn(
          "{}: {} still waits after {} attempts; sessions holding the table: {}",
          table,
          what,
          attempt,
          holders.isEmpty() ? "none left" : String.join("; ", holders));
    } catch (SQLException e) {
      log.warn("{}: {} still waits after {} attempts", table, what, attempt, e);
    }
  }

  private static String tid(long page) {
    return "(" + page + ",0)";
  }

  /**
   * {@code pages} is the size on disk and bounds the walk; the estimates only give the row density.
   */
  private record TableSize(long pages, long estimatedRows, long estimatedPages) {}

  private static TableSize tableSize(Connection connection, String table) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            "SELECT pg_relation_size(oid) / current_setting('block_size')::bigint,"
                + " reltuples::bigint, relpages::bigint FROM pg_class WHERE oid = ?::regclass")) {
      statement.setString(1, table);
      try (ResultSet result = statement.executeQuery()) {
        result.next();
        return new TableSize(result.getLong(1), result.getLong(2), result.getLong(3));
      }
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      // Stop here: the next start resumes from the rows left unconverted.
      Thread.currentThread().interrupt();
      throw new IllegalStateException("marking paths conversion interrupted", e);
    }
  }
}

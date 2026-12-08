package io.openaev.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the marking columns of the chained runs.
 *
 * <ul>
 *   <li>{@code attackpath_execution} and {@code attackpath_finding} (the rows a reader sees) get
 *       {@code marking_levels}: the marking of the step frozen as {@code TYPE:ORDER} values (e.g.
 *       {@code TLP:4}), not as marking ids. A simulation result is never rewritten: deleting a
 *       marking definition scrubs every {@code marking_ids} column, which would rewrite and expose
 *       these rows, while a frozen value survives it. The column is deliberately not named {@code
 *       marking_ids}, so the scrub and the id filter never touch it.
 *   <li>{@code workflow_state_entries} (the engine's own state) gets {@code chaining_marking_ids}:
 *       a run reads it while it runs, with the live definitions. It is not named {@code
 *       marking_ids} either: the marking design never filters this table (the engine would silently
 *       drop entries) nor scrubs it when a definition is deleted.
 * </ul>
 *
 * <p>Each column is nullable, with no default and no backfill, so the change only touches the
 * catalog. A {@code NULL} array reads as the empty set, which every clearance contains: rows
 * written before this migration stay visible, and a marking can only reduce visibility.
 *
 * <p>{@code workflow_state_entries} is the write-hot table of ADR-011. The lock the {@code ALTER}
 * needs is requested under a short {@code lock_timeout} and retried, so the table never queues
 * behind a long transaction (every later query on it would wait behind the queued request). The
 * migration therefore runs outside a transaction: a failed attempt must not abort the next one.
 *
 * <p>No index: nothing searches by marking, and a GIN index would cost every state insert.
 */
@Slf4j
@Component
public class V6_20261207085000000__Add_markings_to_attack_path_and_workflow_state_entries
    extends BaseJavaMigration {

  /** Table, then the column it gets. */
  private static final String[][] COLUMNS = {
    {"attackpath_execution", "marking_levels"},
    {"attackpath_finding", "marking_levels"},
    {"workflow_state_entries", "chaining_marking_ids"}
  };

  private static final String LOCK_TIMEOUT = "5s";
  private static final String LOCK_NOT_AVAILABLE = "55P03";
  private static final long LOCK_RETRY_MILLIS = 2_000L;

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    Connection connection = context.getConnection();
    for (String[] column : COLUMNS) {
      addMarkingColumn(connection, column[0], column[1]);
    }
  }

  private static void addMarkingColumn(Connection connection, String table, String column)
      throws SQLException, InterruptedException {
    String sql = "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + column + " text[]";
    while (true) {
      try (Statement statement = connection.createStatement()) {
        statement.execute("SET lock_timeout = '" + LOCK_TIMEOUT + "'");
        statement.execute(sql);
        return;
      } catch (SQLException e) {
        if (!LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
          throw e;
        }
        log.info("{}: waits for a lock another transaction holds, retrying", table);
        Thread.sleep(LOCK_RETRY_MILLIS);
      } finally {
        try (Statement statement = connection.createStatement()) {
          statement.execute("RESET lock_timeout");
        }
      }
    }
  }
}

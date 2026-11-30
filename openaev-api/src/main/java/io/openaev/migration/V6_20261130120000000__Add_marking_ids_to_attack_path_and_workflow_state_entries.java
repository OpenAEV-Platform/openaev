package io.openaev.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the {@code marking_ids} column to the three tables that carry the marking a step inherits
 * from the data it consumed: {@code attackpath_execution} and {@code attackpath_finding} (the rows
 * a reader sees) and {@code workflow_state_entries} (the engine's own state, which is never listed
 * in {@code openaev.marking.active-tables}).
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
 * <p>No index: the delete scrub of a marking definition scans these tables, which is a rare admin
 * action, and a GIN index would cost every state insert.
 */
@Slf4j
@Component
public class V6_20261130120000000__Add_marking_ids_to_attack_path_and_workflow_state_entries
    extends BaseJavaMigration {

  private static final String[] TABLES = {
    "attackpath_execution", "attackpath_finding", "workflow_state_entries"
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
    for (String table : TABLES) {
      addMarkingColumn(connection, table);
    }
  }

  private static void addMarkingColumn(Connection connection, String table)
      throws SQLException, InterruptedException {
    String sql = "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS marking_ids text[]";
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

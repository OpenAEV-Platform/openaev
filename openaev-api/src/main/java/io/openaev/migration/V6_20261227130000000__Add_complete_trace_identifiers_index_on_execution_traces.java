package io.openaev.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Indexes the assets named by the agentless COMPLETE traces, for the search of the injects played
 * on an asset ({@code InjectSpecification.targetsAsset}). Agent traces name no asset and are left
 * out.
 *
 * <p>Built {@code CONCURRENTLY}, since {@code execution_traces} is written constantly: that cannot
 * run in a transaction, hence {@link #canExecuteInTransaction()}. An interrupted concurrent build
 * leaves an invalid index, which {@code IF NOT EXISTS} would keep: it is dropped and built again.
 */
@Component
public class V6_20261227130000000__Add_complete_trace_identifiers_index_on_execution_traces
    extends BaseJavaMigration {

  public static final String INDEX = "idx_execution_traces_complete_identifiers";

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    migrate(context.getConnection());
  }

  /** Puts {@code connection} in autocommit mode: a concurrent build refuses a transaction. */
  void migrate(Connection connection) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement statement = connection.createStatement()) {
      if (isInvalid(connection)) {
        statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + INDEX);
      }
      statement.execute(
          "CREATE INDEX CONCURRENTLY IF NOT EXISTS "
              + INDEX
              + " ON execution_traces USING gin (execution_context_identifiers)"
              + " WHERE execution_action = 'COMPLETE' AND execution_agent_id IS NULL");
    }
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
}

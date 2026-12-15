package io.openaev.migration;

import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Indexes the asset rows of an asset group expectation, read to compute the group score each reader
 * may see. {@code injects_expectations} grows with use: built concurrently, outside a transaction.
 */
@Component
public class V6_20261214130000000__Index_asset_group_children_of_expectations
    extends BaseJavaMigration {

  private static final String INDEX = "idx_inject_expectation_group_children";

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      if (isInvalid(statement)) {
        statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + INDEX);
      }
      statement.execute(
          "CREATE INDEX CONCURRENTLY IF NOT EXISTS "
              + INDEX
              + " ON injects_expectations (inject_id, asset_group_id, inject_expectation_type)"
              + " WHERE asset_id IS NOT NULL AND agent_id IS NULL");
    }
  }

  /** An index left by an interrupted build is invalid. */
  private static boolean isInvalid(Statement statement) throws Exception {
    try (ResultSet result =
        statement.executeQuery(
            "SELECT NOT indisvalid FROM pg_index WHERE indexrelid = to_regclass('"
                + INDEX
                + "')")) {
      return result.next() && result.getBoolean(1);
    }
  }
}

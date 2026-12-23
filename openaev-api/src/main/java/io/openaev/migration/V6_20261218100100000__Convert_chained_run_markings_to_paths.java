package io.openaev.migration;

import static io.openaev.utils.MigrationTableLocks.runLocked;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Replaces the {@code text[]} marking columns of the chained runs by {@code jsonb} paths (ADR-027):
 * {@code attackpath_execution.marking_levels}, {@code attackpath_finding.marking_levels} and {@code
 * workflow_state_entries.chaining_marking_ids}.
 *
 * <p>The MARKING feature is in development and no customer has used it, so the values of these
 * columns are not converted: each column is dropped and added again as {@code jsonb}, nullable with
 * no default. Both are catalog-only changes: no rewrite, no WAL to pace. A simulation run with the
 * feature on before this migration is relaunched; its rows are unmarked meanwhile.
 *
 * <p>The three swaps run under {@link io.openaev.utils.MigrationTableLocks}, so each lock is taken
 * with a short timeout and retried. A column already {@code jsonb} is left as it is.
 */
@Component
public class V6_20261218100100000__Convert_chained_run_markings_to_paths extends BaseJavaMigration {

  private static final List<String> TABLES =
      List.of("attackpath_execution", "attackpath_finding", "workflow_state_entries");

  @Override
  public void migrate(Context context) throws Exception {
    runLocked(
        context.getConnection(),
        "Chained run marking paths",
        TABLES,
        statement -> {
          swapToJsonb(statement, "attackpath_execution", "marking_levels");
          swapToJsonb(statement, "attackpath_finding", "marking_levels");
          swapToJsonb(statement, "workflow_state_entries", "chaining_marking_ids");
        });
  }

  private static void swapToJsonb(Statement statement, String table, String column)
      throws SQLException {
    statement.execute(
        "DO $$ BEGIN"
            + " IF (SELECT data_type FROM information_schema.columns"
            + " WHERE table_name = '"
            + table
            + "' AND column_name = '"
            + column
            + "') IS DISTINCT FROM 'jsonb' THEN"
            + " ALTER TABLE "
            + table
            + " DROP COLUMN IF EXISTS "
            + column
            + ";"
            + " ALTER TABLE "
            + table
            + " ADD COLUMN "
            + column
            + " jsonb;"
            + " END IF; END $$");
  }
}

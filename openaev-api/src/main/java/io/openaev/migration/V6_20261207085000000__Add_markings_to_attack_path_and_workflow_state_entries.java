package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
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
 * <p>{@code workflow_state_entries} is the write-hot table of ADR-011, and a running platform reads
 * the three tables meanwhile: their locks are taken together with {@code NOWAIT} and retried a
 * bounded number of times ({@link MigrationTableLocks}), so none of them queues behind a long
 * transaction.
 *
 * <p>No index: nothing searches by marking, and a GIN index would cost every state insert.
 */
@Component
public class V6_20261207085000000__Add_markings_to_attack_path_and_workflow_state_entries
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Chained run marking columns",
        List.of("attackpath_execution", "attackpath_finding", "workflow_state_entries"),
        statement -> {
          statement.execute(
              "ALTER TABLE attackpath_execution ADD COLUMN IF NOT EXISTS marking_levels text[]");
          statement.execute(
              "ALTER TABLE attackpath_finding ADD COLUMN IF NOT EXISTS marking_levels text[]");
          statement.execute(
              "ALTER TABLE workflow_state_entries"
                  + " ADD COLUMN IF NOT EXISTS chaining_marking_ids text[]");
        });
  }
}

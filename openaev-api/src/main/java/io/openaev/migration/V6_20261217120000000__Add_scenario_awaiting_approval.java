package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Whether a scenario created from an automated OpenCTI Security Coverage waits for a Launch
 * (#8470). Existing scenarios never waited, so they default to false. The constant default keeps
 * the change in the catalog, without rewriting the table. NOWAIT lock, as the platform writes
 * scenarios meanwhile.
 */
@Component
public class V6_20261217120000000__Add_scenario_awaiting_approval extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Scenario awaiting approval",
        List.of("scenarios"),
        statement ->
            statement.execute(
                """
                ALTER TABLE scenarios
                    ADD COLUMN IF NOT EXISTS scenario_awaiting_approval BOOLEAN NOT NULL DEFAULT false
                """));
  }
}

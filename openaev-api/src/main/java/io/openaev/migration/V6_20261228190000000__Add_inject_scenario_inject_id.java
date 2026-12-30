package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * The scenario inject a simulation inject was copied from (#10794). Existing injects keep no link:
 * nothing stored tells which scenario inject they come from. A nullable column with no default only
 * changes the catalog, without rewriting the table. NOWAIT lock, as the platform writes injects
 * meanwhile.
 */
@Component
public class V6_20261228190000000__Add_inject_scenario_inject_id extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Inject scenario inject id",
        List.of("injects"),
        statement ->
            statement.execute(
                """
                ALTER TABLE injects
                    ADD COLUMN IF NOT EXISTS inject_scenario_inject_id VARCHAR(255)
                """));
  }
}

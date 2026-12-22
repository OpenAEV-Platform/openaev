package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Trace metadata: details a collector gives about the event or alert behind a trace (for example
 * its ID), so that the platform does not have to read them from the collector's link. Null for the
 * traces of collectors that do not send it. NOWAIT lock, as the platform reads traces meanwhile.
 */
@Component
public class V6_20261222160000000__Add_metadata_to_expectation_traces extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Inject expectation trace metadata",
        List.of("injects_expectations_traces"),
        statement ->
            statement.execute(
                "ALTER TABLE injects_expectations_traces ADD COLUMN IF NOT EXISTS inject_expectation_trace_metadata jsonb"));
  }
}

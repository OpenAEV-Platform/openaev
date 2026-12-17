package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * How a finding was observed (#10399): a passive third-party lookup (Shodan, Censys) carries the
 * source's own observation time on its occurrence, and the finding says whether only such lookups
 * reported it. Existing rows were observed by their inject, so they stay active. NOWAIT lock, as
 * the platform writes findings meanwhile.
 */
@Component
public class V6_20261209100000000__Add_finding_observation extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Finding observation",
        List.of("findings", "finding_occurrences"),
        statement -> {
          statement.execute(
              """
              ALTER TABLE findings
                  ADD COLUMN IF NOT EXISTS finding_observation VARCHAR(16)
                      NOT NULL DEFAULT 'ACTIVE'
              """);
          statement.execute(
              """
              ALTER TABLE finding_occurrences
                  ADD COLUMN IF NOT EXISTS finding_occurrence_observed_at TIMESTAMP WITH TIME ZONE,
                  ADD COLUMN IF NOT EXISTS finding_occurrence_observation VARCHAR(16)
                      NOT NULL DEFAULT 'ACTIVE'
              """);
        });
  }
}

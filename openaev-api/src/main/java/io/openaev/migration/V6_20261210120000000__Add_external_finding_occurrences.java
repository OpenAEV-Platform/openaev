package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * External findings (#10469): an occurrence an external source pushed (XTM One distributing a
 * scanner's finding) carries its source, the source's own key, the pushing platform, the run-as
 * author and its withdrawal time; the finding carries the platform that created it. An ingest is
 * idempotent on the source and its key, per finding. Existing rows are inject detections, so the
 * new columns stay null. NOWAIT lock, as the platform writes findings meanwhile.
 */
@Component
public class V6_20261210120000000__Add_external_finding_occurrences extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "External finding occurrences",
        List.of("findings", "finding_occurrences"),
        statement -> {
          statement.execute(
              """
              ALTER TABLE findings
                  ADD COLUMN IF NOT EXISTS finding_origin VARCHAR(64)
              """);
          statement.execute(
              """
              ALTER TABLE finding_occurrences
                  ADD COLUMN IF NOT EXISTS finding_occurrence_source VARCHAR(255),
                  ADD COLUMN IF NOT EXISTS finding_occurrence_external_id VARCHAR(512),
                  ADD COLUMN IF NOT EXISTS finding_occurrence_origin VARCHAR(64),
                  ADD COLUMN IF NOT EXISTS finding_occurrence_author_id VARCHAR(255),
                  ADD COLUMN IF NOT EXISTS finding_occurrence_closed_at TIMESTAMP WITH TIME ZONE
              """);
          statement.execute(
              """
              CREATE UNIQUE INDEX IF NOT EXISTS finding_occurrences_finding_source_external_unique
                  ON finding_occurrences (finding_occurrence_finding_id,
                      finding_occurrence_source, finding_occurrence_external_id)
                  WHERE finding_occurrence_external_id IS NOT NULL
              """);
        });
  }
}

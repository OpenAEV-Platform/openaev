package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Remembers what the last full contract sync of an external injector received, so a registration
 * that brings the same contracts can skip the sync. Nullable, no backfill: an injector without a
 * value runs one full sync at its next registration, as before.
 */
@Component
public class V6_20261202180000000__Add_contracts_sync_marker_to_injectors
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          """
          ALTER TABLE injectors
              ADD COLUMN IF NOT EXISTS injector_contracts_hash VARCHAR(64),
              ADD COLUMN IF NOT EXISTS injector_contracts_synced_at TIMESTAMP WITH TIME ZONE;
          """);
    }
  }
}

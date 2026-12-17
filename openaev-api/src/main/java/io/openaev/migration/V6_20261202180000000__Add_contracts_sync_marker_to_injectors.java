package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/** Contracts sync marker of an injector; NOWAIT lock, as the platform reads injectors meanwhile. */
@Component
public class V6_20261202180000000__Add_contracts_sync_marker_to_injectors
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Injector contracts sync marker",
        List.of("injectors"),
        statement ->
            statement.execute(
                """
                ALTER TABLE injectors
                    ADD COLUMN IF NOT EXISTS injector_contracts_hash VARCHAR(64),
                    ADD COLUMN IF NOT EXISTS injector_contracts_synced_at TIMESTAMP WITH TIME ZONE
                """));
  }
}

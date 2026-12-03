package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the contracts sync marker of an external injector: the fingerprint of the registration that
 * fed its last full contract sync, and when that sync ran. Nullable, no default and no backfill:
 * the first registration of each injector fills them. Idempotent.
 *
 * <p>During a rolling upgrade the platform on the earlier version registers its injectors every 40
 * s, in transactions that read {@code injectors}. The {@code ALTER TABLE} takes its lock without
 * waiting (see {@link MigrationTableLocks}), so it never queues the platform's reads behind it.
 */
@Component
public class V6_20261202180000000__Add_contracts_sync_marker_to_injectors
    extends BaseJavaMigration {

  private final MigrationTableLocks.Retry retry;

  public V6_20261202180000000__Add_contracts_sync_marker_to_injectors() {
    this(MigrationTableLocks.RETRY);
  }

  V6_20261202180000000__Add_contracts_sync_marker_to_injectors(MigrationTableLocks.Retry retry) {
    this.retry = retry;
  }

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
                """),
        retry);
  }
}

package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Execution threshold overrides (#9415): per inject, and a default per injector contract. Both are
 * nullable: null falls back to the next level, then to the platform setting. NOWAIT lock, as the
 * platform reads both tables meanwhile.
 */
@Component
public class V6_20261205210000000__Add_execution_threshold_overrides extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Execution threshold overrides",
        List.of("injects", "injectors_contracts"),
        statement -> {
          statement.execute(
              """
              ALTER TABLE injects
                  ADD COLUMN IF NOT EXISTS inject_execution_threshold_minutes INTEGER
                  CHECK (inject_execution_threshold_minutes BETWEEN 1 AND 1440)
              """);
          statement.execute(
              """
              ALTER TABLE injectors_contracts
                  ADD COLUMN IF NOT EXISTS injector_contract_execution_threshold_minutes INTEGER
                  CHECK (injector_contract_execution_threshold_minutes BETWEEN 1 AND 1440)
              """);
        });
  }
}

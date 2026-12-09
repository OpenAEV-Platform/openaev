package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/** Process start time of an injector; NOWAIT lock, as the platform reads injectors meanwhile. */
@Component
public class V6_20261208190000000__Add_started_at_to_injectors extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Injector process start time",
        List.of("injectors"),
        statement ->
            statement.execute(
                """
                ALTER TABLE injectors
                    ADD COLUMN IF NOT EXISTS injector_started_at TIMESTAMP WITH TIME ZONE
                """));
  }
}

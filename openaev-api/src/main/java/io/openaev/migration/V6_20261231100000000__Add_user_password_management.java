package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

@Component
public class V6_20261231100000000__Add_user_password_management extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          "ALTER TABLE users ADD COLUMN IF NOT EXISTS user_sso_managed BOOLEAN NOT NULL DEFAULT FALSE");
      statement.execute(
          "ALTER TABLE users ADD COLUMN IF NOT EXISTS user_password_change_required BOOLEAN NOT NULL DEFAULT FALSE");
      // Only an SSO login records USER_CREATED. An account whose event the retention purged is
      // marked at its next SSO login.
      statement.execute(
          """
          UPDATE users SET user_sso_managed = TRUE
          WHERE user_sso_managed = FALSE
            AND user_id IN (
              SELECT user_id FROM user_events WHERE user_event_type = 'USER_CREATED')
          """);
    }
  }
}

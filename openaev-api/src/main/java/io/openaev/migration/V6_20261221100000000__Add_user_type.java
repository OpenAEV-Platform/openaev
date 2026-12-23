package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

@Component
public class V6_20261221100000000__Add_user_type extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          "ALTER TABLE users ADD COLUMN IF NOT EXISTS user_type VARCHAR(255) NOT NULL DEFAULT 'STANDARD'");
      statement.execute("ALTER TABLE users DROP CONSTRAINT IF EXISTS users_user_type_check");
      statement.execute(
          "ALTER TABLE users ADD CONSTRAINT users_user_type_check CHECK (user_type IN ('STANDARD', 'SERVICE'))");
      // Email patterns of ReservedServiceAccount, frozen here: AGENT, OPENCTI_CONNECTOR,
      // CATALOG_CONNECTOR, XTM_PEER
      statement.execute(
          """
          UPDATE users SET user_type = 'SERVICE'
          WHERE user_type <> 'SERVICE'
            AND (lower(user_email) LIKE 'service-%@openaev.invalid'
              OR lower(user_email) LIKE 'connector-opencti-%@openaev.invalid'
              OR lower(user_email) LIKE 'connector-catalog-%@openaev.invalid'
              OR lower(user_email) LIKE '%@xtm.%.filigran.io')
          """);
    }
  }
}

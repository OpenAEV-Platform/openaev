package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

@Component
public class V6_20261217141400072__add_stix_bundle_processing_queue extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          """
        CREATE TABLE IF NOT EXISTS stix_bundle_queue_items (
          stix_bundle_queue_item_id VARCHAR(255) PRIMARY KEY,
          stix_bundle_queue_item_contents TEXT NOT NULL,
          stix_bundle_queue_item_processing_status VARCHAR(255) NOT NULL,
          stix_bundle_queue_item_last_processed_at TIMESTAMP WITH TIME ZONE,
          stix_bundle_queue_item_created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
          stix_bundle_queue_item_updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
          stix_bundle_queue_item_user VARCHAR(255) NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
          tenant_id VARCHAR(255) NOT NULL REFERENCES tenants(tenant_id) ON DELETE CASCADE
        );
      """);
      statement.execute(
          """
          CREATE INDEX IF NOT EXISTS idx_stix_bundle_queue_items_poll
          ON stix_bundle_queue_items (
            tenant_id,
            stix_bundle_queue_item_processing_status,
            stix_bundle_queue_item_last_processed_at,
            stix_bundle_queue_item_created_at,
            stix_bundle_queue_item_id
          );
        """);
      statement.execute(
          """
          CREATE INDEX IF NOT EXISTS idx_stix_bundle_queue_items_user
          ON stix_bundle_queue_items (stix_bundle_queue_item_user);
          """);
    }
  }
}

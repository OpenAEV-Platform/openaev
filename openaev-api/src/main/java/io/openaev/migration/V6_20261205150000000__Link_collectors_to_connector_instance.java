package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Links a collector to the connector instance it was deployed from. Until now the instance was
 * found through {@code connector_instance_configurations}: the configuration whose key is the
 * collector id key and whose JSON value contains the collector id. The relation replaces that
 * lookup; the backfill reads it once so existing collectors keep their instance. Deleting the
 * instance clears the relation. A rerun changes nothing.
 */
@Component
public class V6_20261205150000000__Link_collectors_to_connector_instance
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          """
          ALTER TABLE collectors
            ADD COLUMN IF NOT EXISTS collector_connector_instance VARCHAR(255);
          """);
      statement.execute(
          """
          DO $$
          BEGIN
            IF NOT EXISTS (
              SELECT 1 FROM pg_constraint WHERE conname = 'collectors_connector_instance_fkey'
            ) THEN
              ALTER TABLE collectors
                ADD CONSTRAINT collectors_connector_instance_fkey
                FOREIGN KEY (collector_connector_instance)
                REFERENCES connector_instances (connector_instance_id) ON DELETE SET NULL;
            END IF;
          END $$;
          """);
      statement.execute(
          """
          CREATE INDEX IF NOT EXISTS idx_collectors_connector_instance
            ON collectors (collector_connector_instance);
          """);
      statement.execute(
          """
          UPDATE collectors c
          SET collector_connector_instance = conf.connector_instance_id
          FROM connector_instance_configurations conf
          JOIN connector_instances instance
            ON instance.connector_instance_id = conf.connector_instance_id
          WHERE c.collector_connector_instance IS NULL
            AND conf.connector_instance_configuration_key = 'COLLECTOR_ID'
            AND jsonb_exists(conf.connector_instance_configuration_value, c.collector_id)
            AND instance.tenant_id = c.tenant_id;
          """);
    }
  }
}

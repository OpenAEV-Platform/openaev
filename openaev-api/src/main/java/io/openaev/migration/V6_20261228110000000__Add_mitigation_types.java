package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Lets the mitigations table hold every kind of mitigation: the ones collectors import, the
 * templates written on an action, and the ones written for one inject. The existing rows are
 * collector ones and keep their values; the new columns only add, so nothing is backfilled but the
 * type, which the column default fills.
 */
@Component
public class V6_20261228110000000__Add_mitigation_types extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      // The type is the Java class of the row. Existing rows come from collectors, so both the type
      // and the author default to COLLECTOR.
      statement.execute(
          """
          ALTER TABLE mitigations
            ADD COLUMN IF NOT EXISTS mitigation_type VARCHAR(255) NOT NULL DEFAULT 'COLLECTOR',
            ADD COLUMN IF NOT EXISTS mitigation_control_type VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_security_platform VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_platform VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_architecture VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_privilege VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_os_version TEXT,
            ADD COLUMN IF NOT EXISTS mitigation_content JSONB NOT NULL DEFAULT '{}',
            ADD COLUMN IF NOT EXISTS mitigation_details JSONB,
            ADD COLUMN IF NOT EXISTS mitigation_source VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_author guidance_author_enum NOT NULL DEFAULT 'COLLECTOR',
            ADD COLUMN IF NOT EXISTS mitigation_outdated BOOLEAN NOT NULL DEFAULT false,
            ADD COLUMN IF NOT EXISTS mitigation_injector_contract_id VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_inject_id VARCHAR(255),
            ADD COLUMN IF NOT EXISTS mitigation_asset_id VARCHAR(255);
          """);
      // Action and inject mitigations have no external id: only collector ones do, which the check
      // below keeps. The STIX id, log sources and threat hunting techniques move to
      // mitigation_details: no collector writes the table yet, so there is nothing to copy.
      statement.execute(
          """
          ALTER TABLE mitigations
            ALTER COLUMN mitigation_external_id DROP NOT NULL,
            DROP COLUMN IF EXISTS mitigation_stix_id,
            DROP COLUMN IF EXISTS mitigation_log_sources,
            DROP COLUMN IF EXISTS mitigation_threat_hunting_techniques;
          """);
      // The contract key is (id, tenant): naming both, a mitigation can only point to a contract
      // of its own tenant. Deleting the parent (action, inject, asset or security platform)
      // deletes the mitigations written for it.
      statement.execute(
          """
          ALTER TABLE mitigations
            DROP CONSTRAINT IF EXISTS mitigations_injector_contract_fk,
            DROP CONSTRAINT IF EXISTS mitigations_inject_fk,
            DROP CONSTRAINT IF EXISTS mitigations_asset_fk,
            DROP CONSTRAINT IF EXISTS mitigations_security_platform_fk;
          ALTER TABLE mitigations
            ADD CONSTRAINT mitigations_injector_contract_fk
              FOREIGN KEY (mitigation_injector_contract_id, tenant_id)
              REFERENCES injectors_contracts (injector_contract_id, tenant_id) ON DELETE CASCADE,
            ADD CONSTRAINT mitigations_inject_fk
              FOREIGN KEY (mitigation_inject_id) REFERENCES injects (inject_id) ON DELETE CASCADE,
            ADD CONSTRAINT mitigations_asset_fk
              FOREIGN KEY (mitigation_asset_id) REFERENCES assets (asset_id) ON DELETE CASCADE,
            ADD CONSTRAINT mitigations_security_platform_fk
              FOREIGN KEY (mitigation_security_platform) REFERENCES assets (asset_id)
              ON DELETE CASCADE;
          """);
      // Each type has its own parent: a collector mitigation has an external id and the collector
      // as author, an action one a contract, an inject one an inject (and maybe an asset). Action
      // and inject mitigations are written by a person or the AI, for a control type, and never
      // carry a collector's ids, so a collector upsert can never match them.
      statement.execute(
          """
          ALTER TABLE mitigations
            DROP CONSTRAINT IF EXISTS mitigations_type_check;
          ALTER TABLE mitigations
            ADD CONSTRAINT mitigations_type_check CHECK (
              (mitigation_type = 'COLLECTOR'
                AND mitigation_external_id IS NOT NULL
                AND mitigation_injector_contract_id IS NULL
                AND mitigation_inject_id IS NULL
                AND mitigation_asset_id IS NULL
                AND mitigation_author = 'COLLECTOR')
              OR (mitigation_type = 'ACTION'
                AND mitigation_external_id IS NULL
                AND mitigation_injector_contract_id IS NOT NULL
                AND mitigation_inject_id IS NULL
                AND mitigation_asset_id IS NULL
                AND mitigation_author IN ('HUMAN', 'AI')
                AND mitigation_source IS NULL
                AND mitigation_control_type IS NOT NULL)
              OR (mitigation_type = 'INJECT'
                AND mitigation_external_id IS NULL
                AND mitigation_inject_id IS NOT NULL
                AND mitigation_injector_contract_id IS NULL
                AND mitigation_author IN ('HUMAN', 'AI')
                AND mitigation_source IS NULL
                AND mitigation_control_type IS NOT NULL)
            );
          """);
      // A template is unique per action, vendor, control type and environment, a missing part
      // counting as a value: the same need cannot be written twice. The OS version is free text, so
      // its hash is indexed.
      statement.execute(
          """
          CREATE UNIQUE INDEX IF NOT EXISTS uk_mitigations_action_template
            ON mitigations (tenant_id, mitigation_injector_contract_id, mitigation_security_platform,
              mitigation_control_type, mitigation_platform, mitigation_architecture,
              mitigation_privilege, md5(mitigation_os_version)) NULLS NOT DISTINCT
            WHERE mitigation_type = 'ACTION';
          """);
      // One index per foreign key: a delete of the parent checks this table once per row.
      statement.execute(
          """
          CREATE INDEX IF NOT EXISTS idx_mitigations_injector_contract
            ON mitigations (mitigation_injector_contract_id, tenant_id);
          CREATE INDEX IF NOT EXISTS idx_mitigations_inject ON mitigations (mitigation_inject_id);
          CREATE INDEX IF NOT EXISTS idx_mitigations_asset ON mitigations (mitigation_asset_id);
          CREATE INDEX IF NOT EXISTS idx_mitigations_security_platform
            ON mitigations (mitigation_security_platform);
          """);
    }
  }
}

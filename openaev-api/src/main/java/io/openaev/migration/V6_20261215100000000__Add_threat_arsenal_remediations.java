package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the remediation of a threat arsenal action: the fix of the root cause, one per injector
 * contract. The table is new and empty, so nothing is backfilled.
 */
@Component
public class V6_20261215100000000__Add_threat_arsenal_remediations extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      // Who wrote the remediation, shared with the mitigations. Not author_enum: that type holds
      // AI_OUTDATED for the detection rules, while a remediation of either author gets outdated.
      statement.execute(
          """
          DO $$
          BEGIN
            CREATE TYPE guidance_author_enum AS ENUM ('HUMAN', 'AI', 'OUTDATED');
          EXCEPTION
            WHEN duplicate_object THEN NULL;
          END
          $$;
          """);
      // The contract key is (id, tenant): the foreign key names both, so a remediation can only
      // point to a contract of its own tenant. Deleting the action deletes its remediation.
      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS threat_arsenal_remediations (
            threat_arsenal_remediation_id VARCHAR(255) NOT NULL PRIMARY KEY,
            tenant_id VARCHAR(255) NOT NULL
              REFERENCES tenants (tenant_id) ON DELETE CASCADE,
            threat_arsenal_remediation_injector_contract_id VARCHAR(255) NOT NULL,
            threat_arsenal_remediation_title TEXT NOT NULL,
            threat_arsenal_remediation_summary TEXT,
            threat_arsenal_remediation_impact TEXT,
            threat_arsenal_remediation_rollback TEXT,
            threat_arsenal_remediation_patch_status VARCHAR(255) NOT NULL DEFAULT 'PATCH',
            threat_arsenal_remediation_no_patch_reason TEXT,
            threat_arsenal_remediation_prerequisites JSONB NOT NULL DEFAULT '[]',
            threat_arsenal_remediation_steps JSONB NOT NULL DEFAULT '[]',
            threat_arsenal_remediation_references JSONB NOT NULL DEFAULT '[]',
            threat_arsenal_remediation_base_criticality VARCHAR(255) NOT NULL DEFAULT 'UNKNOWN',
            threat_arsenal_remediation_author guidance_author_enum NOT NULL DEFAULT 'HUMAN',
            threat_arsenal_remediation_created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
            threat_arsenal_remediation_updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
            CONSTRAINT threat_arsenal_remediations_injector_contract_fk
              FOREIGN KEY (threat_arsenal_remediation_injector_contract_id, tenant_id)
              REFERENCES injectors_contracts (injector_contract_id, tenant_id) ON DELETE CASCADE,
            CONSTRAINT threat_arsenal_remediations_injector_contract_unique
              UNIQUE (tenant_id, threat_arsenal_remediation_injector_contract_id),
            -- A remediation without a patch says why, and only such a remediation has a reason.
            CONSTRAINT threat_arsenal_remediations_no_patch_reason_check
              CHECK ((threat_arsenal_remediation_patch_status = 'NO_PATCH')
                = (threat_arsenal_remediation_no_patch_reason IS NOT NULL
                  AND btrim(threat_arsenal_remediation_no_patch_reason) <> ''))
          );
          """);
    }
  }
}

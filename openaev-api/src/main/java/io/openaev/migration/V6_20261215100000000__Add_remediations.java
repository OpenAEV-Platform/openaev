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
public class V6_20261215100000000__Add_remediations extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      // Who wrote the remediation, shared with the mitigations. Not author_enum: that type mixes
      // the author with AI_OUTDATED, while here whether the text is outdated is its own column.
      statement.execute(
          """
          DO $$
          BEGIN
            CREATE TYPE guidance_author_enum AS ENUM ('HUMAN', 'AI');
          EXCEPTION
            WHEN duplicate_object THEN NULL;
          END
          $$;
          """);
      // The contract key is (id, tenant): the foreign key names both, so a remediation can only
      // point to a contract of its own tenant. Deleting the action deletes its remediation.
      statement.execute(
          """
          CREATE TABLE IF NOT EXISTS remediations (
            remediation_id VARCHAR(255) NOT NULL PRIMARY KEY,
            tenant_id VARCHAR(255) NOT NULL
              REFERENCES tenants (tenant_id) ON DELETE CASCADE,
            remediation_injector_contract_id VARCHAR(255) NOT NULL,
            remediation_title TEXT NOT NULL,
            remediation_summary TEXT,
            remediation_impact TEXT,
            remediation_rollback TEXT,
            remediation_patch_status VARCHAR(255) NOT NULL DEFAULT 'PATCH',
            remediation_no_patch_reason TEXT,
            remediation_prerequisites JSONB NOT NULL DEFAULT '[]',
            remediation_steps JSONB NOT NULL DEFAULT '[]',
            remediation_references JSONB NOT NULL DEFAULT '[]',
            remediation_base_criticality VARCHAR(255) NOT NULL DEFAULT 'UNKNOWN',
            remediation_author guidance_author_enum NOT NULL DEFAULT 'HUMAN',
            remediation_outdated BOOLEAN NOT NULL DEFAULT false,
            remediation_created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
            remediation_updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
            CONSTRAINT remediations_injector_contract_fk
              FOREIGN KEY (remediation_injector_contract_id, tenant_id)
              REFERENCES injectors_contracts (injector_contract_id, tenant_id) ON DELETE CASCADE,
            CONSTRAINT remediations_injector_contract_unique
              UNIQUE (tenant_id, remediation_injector_contract_id),
            -- A remediation without a patch says why, and only such a remediation has a reason.
            CONSTRAINT remediations_no_patch_reason_check
              CHECK ((remediation_patch_status = 'NO_PATCH')
                = (remediation_no_patch_reason IS NOT NULL
                  AND btrim(remediation_no_patch_reason) <> ''))
          );
          """);
    }
  }
}

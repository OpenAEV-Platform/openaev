package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Attack Surface Management: external sources (asm_sources) and the findings they report
 * (asm_findings). Additive, tenant-scoped like {@code vulnerabilities}: no existing row changes.
 */
@Component
public class V6_20261201110000000__Add_asm_source_and_asm_finding_tables extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.executeUpdate(
          """
          CREATE TABLE IF NOT EXISTS asm_sources (
              asm_source_id varchar(255) NOT NULL,
              asm_source_name varchar(255) NOT NULL,
              asm_source_external_base_url varchar(255),
              tenant_id varchar(255) NOT NULL,
              PRIMARY KEY (asm_source_id),
              CONSTRAINT fk_asm_sources_tenant
                  FOREIGN KEY (tenant_id) REFERENCES tenants(tenant_id) ON DELETE CASCADE
          );
          CREATE INDEX IF NOT EXISTS idx_asm_sources_tenant ON asm_sources(tenant_id);
          """);

      statement.executeUpdate(
          """
          CREATE TABLE IF NOT EXISTS asm_findings (
              asm_finding_id varchar(255) NOT NULL,
              asm_finding_source_id varchar(255) NOT NULL,
              asm_finding_title varchar(255) NOT NULL,
              asm_finding_description text,
              asm_finding_last_seen timestamp,
              asm_finding_severity varchar(50) NOT NULL,
              asm_finding_external_id varchar(255),
              asm_finding_type varchar(255),
              asm_finding_finding varchar(255) REFERENCES findings(finding_id) ON DELETE SET NULL,
              asm_finding_external_uri varchar(255),
              asm_finding_asset varchar(255) NOT NULL REFERENCES assets(asset_id) ON DELETE CASCADE,
              tenant_id varchar(255) NOT NULL,
              PRIMARY KEY (asm_finding_id),
              CONSTRAINT fk_asm_findings_source
                  FOREIGN KEY (asm_finding_source_id) REFERENCES asm_sources(asm_source_id) ON DELETE CASCADE,
              CONSTRAINT fk_asm_findings_tenant
                  FOREIGN KEY (tenant_id) REFERENCES tenants(tenant_id) ON DELETE CASCADE
          );
          CREATE INDEX IF NOT EXISTS idx_asm_findings_tenant ON asm_findings(tenant_id);
          CREATE INDEX IF NOT EXISTS idx_asm_findings_asset ON asm_findings(asm_finding_asset);
          CREATE INDEX IF NOT EXISTS idx_asm_findings_source ON asm_findings(asm_finding_source_id);
          """);
    }
  }
}

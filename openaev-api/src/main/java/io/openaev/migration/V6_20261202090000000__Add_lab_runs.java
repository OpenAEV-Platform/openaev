package io.openaev.migration;

import io.openaev.utils.MigrationTableLocks;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Creates {@code lab_runs}, the runs of atomic testings on lab VMs, and {@code lab_runs_assets},
 * the lab endpoints each run targets. Both tables are new and empty; their foreign keys lock {@code
 * injects} and {@code assets}, taken without queueing behind a running platform.
 */
@Component
public class V6_20261202090000000__Add_lab_runs extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    MigrationTableLocks.runLocked(
        context.getConnection(),
        "Lab runs",
        List.of("injects", "assets"),
        statement -> {
          statement.execute(
              """
              CREATE TABLE IF NOT EXISTS lab_runs (
                lab_run_id VARCHAR(255) NOT NULL PRIMARY KEY,
                tenant_id VARCHAR(255) NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
                lab_run_mode VARCHAR(50) NOT NULL,
                lab_run_status VARCHAR(50) NOT NULL,
                lab_run_inject VARCHAR(255) REFERENCES injects (inject_id) ON DELETE SET NULL,
                lab_run_provider VARCHAR(50),
                lab_run_vms TEXT[] NOT NULL DEFAULT '{}',
                lab_run_error TEXT,
                lab_run_created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                lab_run_updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                lab_run_ended_at TIMESTAMPTZ
              );
              """);
          statement.execute(
              """
              CREATE TABLE IF NOT EXISTS lab_runs_assets (
                lab_run_id VARCHAR(255) NOT NULL
                  REFERENCES lab_runs (lab_run_id) ON DELETE CASCADE,
                asset_id VARCHAR(255) NOT NULL REFERENCES assets (asset_id) ON DELETE CASCADE,
                PRIMARY KEY (lab_run_id, asset_id)
              );
              """);
          statement.execute(
              "CREATE INDEX IF NOT EXISTS idx_lab_runs_tenant_status"
                  + " ON lab_runs (tenant_id, lab_run_status);");
          statement.execute(
              "CREATE INDEX IF NOT EXISTS idx_lab_runs_inject ON lab_runs (lab_run_inject);");
          statement.execute(
              "CREATE INDEX IF NOT EXISTS idx_lab_runs_assets_asset"
                  + " ON lab_runs_assets (asset_id);");
        });
  }
}

package io.openaev.migration;

import io.openaev.utils.MigrationConcurrentIndex;
import java.sql.Connection;
import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

// Every contract load reads its injector links by contract; the primary key starts with injector.
@Component
public class V6_20261130120000000__Add_contract_index_on_injector_contract_links
    extends BaseJavaMigration {

  public static final String INDEX = "idx_injectors_injector_contracts_contract";

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    migrate(context.getConnection());
  }

  void migrate(Connection connection) throws SQLException {
    MigrationConcurrentIndex.create(
        connection, INDEX, "injectors_injector_contracts (injector_contract_id, tenant_id)");
  }
}

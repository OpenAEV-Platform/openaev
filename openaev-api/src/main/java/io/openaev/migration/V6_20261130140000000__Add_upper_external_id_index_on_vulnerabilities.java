package io.openaev.migration;

import io.openaev.utils.MigrationConcurrentIndex;
import java.sql.Connection;
import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

// The lookups of vulnerabilities by external id compare in uppercase: upper(external id) in (<ids
// uppercased in Java>). The unique constraint indexes the id as stored, so they scan the whole
// table. The index leads with the expression, as the tenant filter of the lookup that does not name
// a tenant is can_access_tenant(tenant_id), which no index can serve.
@Component
public class V6_20261130140000000__Add_upper_external_id_index_on_vulnerabilities
    extends BaseJavaMigration {

  public static final String INDEX = "idx_vulnerabilities_external_id_upper";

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
        connection, INDEX, "vulnerabilities (upper(vulnerability_external_id), tenant_id)");
  }
}

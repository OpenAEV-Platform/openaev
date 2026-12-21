package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Removes AGENT_DOCUMENT_ACCESS, dropped from the capability enum: the implant now reads documents
 * with the inject's authorisation code (RESOLVE_INJECT_DOCUMENT). A remaining row would fail the
 * loading of its role.
 */
@Component
public class V6_20261221100000000__Remove_agent_document_access_capability
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          "DELETE FROM roles_capabilities WHERE capability = 'AGENT_DOCUMENT_ACCESS'");
    }
  }
}

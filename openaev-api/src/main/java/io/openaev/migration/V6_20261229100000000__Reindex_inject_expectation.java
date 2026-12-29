package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Rebuilds the {@code expectation-inject} index, so that existing documents carry the verdict of
 * each security platform (issue #10744).
 */
@Component
public class V6_20261229100000000__Reindex_inject_expectation extends BaseJavaMigration {

  private static final String EXPECTATION_INDEX_TYPE = "expectation-inject";

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          "DELETE FROM indexing_status WHERE indexing_status_type = '"
              + EXPECTATION_INDEX_TYPE
              + "';");
    }
  }
}

package io.openaev.migration;

import io.openaev.service.EsIndexingUtils;
import java.sql.Statement;
import java.time.Instant;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Requests an in-place re-feed of the {@code expectation-inject} index, so that existing documents
 * carry the verdict of each security platform (issue #10744).
 */
@Component
public class V6_20261230160000000__Reindex_inject_expectation extends BaseJavaMigration {

  private static final String EXPECTATION_INDEX_TYPE = "expectation-inject";

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.executeUpdate(
          "UPDATE indexing_status SET indexing_status_indexing_date = '"
              + Instant.EPOCH
              + "', indexing_status_last_id = NULL"
              + " WHERE indexing_status_type = '"
              + EXPECTATION_INDEX_TYPE
              + "' AND indexing_status_indexing_date < '"
              + EsIndexingUtils.REINDEX_REQUESTED_THRESHOLD
              + "'");
    }
    EsIndexingUtils.requestRefeedAtStartup(EXPECTATION_INDEX_TYPE);
  }
}

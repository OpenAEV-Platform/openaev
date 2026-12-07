package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Rebuilds the inject-expectation index after fixing the security platforms of asset-group
 * documents.
 *
 * <p>The expectation indexing query attributed security platforms to an asset-group expectation
 * only from its own results and from its agent-level children. An asset-group row carries no result
 * of its own (the rollup only sets its score), so when the members of the group are agentless
 * assets, whose results sit on the asset-level rows, the asset-group document was indexed with an
 * empty {@code base_security_platforms_side}: the asset group's expectation list showed "-" on the
 * group row while each asset row showed its security platform. The query now takes the platforms
 * of the group's leaves (agent-level children, or the asset-level row of an agentless asset), and
 * an asset-level change now reindexes its asset-group parent.
 *
 * <p>This migration converges the documents indexed before the fix. Dropping the {@code
 * indexing_status} row of the type makes the engine driver drop, recreate and fully re-feed that
 * index from PostgreSQL at the next startup, so only the affected type is rebuilt. Idempotent and
 * lock-light (targeted DELETE on a tiny bookkeeping table).
 */
@Component
public class V6_20261207080000000__Reindex_expectations_after_asset_group_leaf_platforms_fix
    extends BaseJavaMigration {

  static final String EXPECTATION_INDEX_TYPE = "expectation-inject";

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

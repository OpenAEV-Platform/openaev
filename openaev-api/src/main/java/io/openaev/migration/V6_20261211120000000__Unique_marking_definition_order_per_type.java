package io.openaev.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Only one marking definition of a type may hold an order in a tenant (#10541): two of them would
 * be the same clearance level under two names. Replaces the non-unique type and order index by a
 * unique one.
 *
 * <p>Definitions that already share a type and order are never renumbered here, since an order
 * decides who sees what: they are logged, the non-unique index is kept, and an admin gives one of
 * them another order. The service refuses any new pair either way.
 */
@Slf4j
@Component
public class V6_20261211120000000__Unique_marking_definition_order_per_type
    extends BaseJavaMigration {

  static final String UNIQUE_INDEX = "idx_marking_definitions_type_order_tenant_uq";
  static final String OLD_INDEX = "idx_marking_definitions_type_order_tenant";

  @Override
  public void migrate(Context context) throws Exception {
    Connection connection = context.getConnection();
    if (logDuplicates(connection)) {
      return;
    }
    try (Statement statement = connection.createStatement()) {
      statement.execute(
          "CREATE UNIQUE INDEX IF NOT EXISTS "
              + UNIQUE_INDEX
              + " ON marking_definitions"
              + " (LOWER(marking_definition_type), marking_definition_order, tenant_id)");
      statement.execute("DROP INDEX IF EXISTS " + OLD_INDEX);
    }
  }

  // True when at least one tenant has two definitions of one type at one order.
  private static boolean logDuplicates(Connection connection) throws Exception {
    boolean found = false;
    try (Statement statement = connection.createStatement();
        ResultSet rows =
            statement.executeQuery(
                "SELECT tenant_id, LOWER(marking_definition_type), marking_definition_order,"
                    + " string_agg(marking_definition_definition, ', '"
                    + " ORDER BY marking_definition_definition)"
                    + " FROM marking_definitions"
                    + " GROUP BY tenant_id, LOWER(marking_definition_type), marking_definition_order"
                    + " HAVING COUNT(*) > 1")) {
      while (rows.next()) {
        found = true;
        log.warn(
            "Marking definitions {} of tenant {} share type {} and order {}: give one of them"
                + " another order, the unique index {} is not created until then",
            rows.getString(4),
            rows.getString(1),
            rows.getString(2).toUpperCase(),
            rows.getInt(3),
            UNIQUE_INDEX);
      }
    }
    return found;
  }
}

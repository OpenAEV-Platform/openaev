package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Repeats the widget rewrite of {@link V6_20260725110000000__Rename_endpoint_engine_model_to_asset}
 * on the widgets imported after it ran: the starter pack dashboards, and any dashboard exported
 * before the rename, still named the retired {@code endpoint} entity and its fields, and widget
 * queries naming it are refused.
 *
 * <p>Rewrites only the {@code base_entity} filter values, whole quoted field names ({@code
 * vulnerable-endpoint} and the host-only {@code endpoint_*} fields are untouched), and the
 * lowercase title and series name seeded by the starter pack, on the widgets of the {@code
 * endpoint} entity only. Idempotent: the rewrites no longer match once applied.
 */
@Component
public class V6_20261207220000000__Repoint_imported_widgets_from_endpoint_to_asset
    extends BaseJavaMigration {

  private static final String BASE_ENTITY_ENDPOINT =
      "'(\"key\": \"base_entity\"[^}]*\"values\": \\[[^]]*)\"endpoint\"'";

  private static final String[] RENAMED_FIELDS = {
    "name",
    "description",
    "external_reference",
    "category",
    "ips",
    "hostname",
    "mac_addresses",
    "seen_ip"
  };

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      // Before the repoint below, the only way to tell the widgets on the endpoint entity.
      statement.executeUpdate(
          "UPDATE widgets SET widget_config = REPLACE(REPLACE("
              + "widget_config::text, '\"title\": \"endpoints\"', '\"title\": \"assets\"'), "
              + "'\"name\": \"endpoints\"', '\"name\": \"assets\"')::jsonb "
              + "WHERE widget_config::text LIKE '%\"endpoints\"%' "
              + "AND widget_config::text ~ "
              + BASE_ENTITY_ENDPOINT
              + ";");

      // The greedy match replaces only the last "endpoint" of a values list: repeat until none is
      // left.
      int updated;
      do {
        updated =
            statement.executeUpdate(
                "UPDATE widgets SET widget_config = regexp_replace("
                    + "widget_config::text, "
                    + BASE_ENTITY_ENDPOINT
                    + ", '\\1\"asset\"', 'g')::jsonb "
                    + "WHERE widget_config::text ~ "
                    + BASE_ENTITY_ENDPOINT
                    + ";");
      } while (updated > 0);

      for (String field : RENAMED_FIELDS) {
        statement.executeUpdate(
            "UPDATE widgets SET widget_config = REPLACE("
                + "widget_config::text, '\"endpoint_"
                + field
                + "\"', '\"asset_"
                + field
                + "\"')::jsonb "
                + "WHERE widget_config::text LIKE '%\"endpoint_"
                + field
                + "\"%';");
      }
    }
  }
}

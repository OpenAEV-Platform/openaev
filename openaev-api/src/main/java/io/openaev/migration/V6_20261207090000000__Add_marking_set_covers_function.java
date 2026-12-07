package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds {@code marking_set_covers(holder, required)}: true when a reader holding the markings {@code
 * holder} also holds every marking of {@code required}, once the holder is expanded downward as a
 * clearance is (TLP:RED covers TLP:AMBER covers TLP:GREEN: same definition type, an order lower or
 * equal to a held one).
 *
 * <p>The chained-run writers use it to lower the marking of a value that two producers of different
 * restriction both found: the stored marking is replaced by the new one only when the new one is
 * strictly less restrictive, that is {@code marking_set_covers(stored, new) AND NOT
 * marking_set_covers(new, stored)}. Two markings of unrelated types cover each other in neither
 * direction, so the stored one is kept (fail-closed). An id that is no definition (deleted) only
 * covers itself.
 *
 * <p>Marking ids are globally unique, so the function joins no tenant: it answers a question about
 * the ids it is given and returns nothing else. Idempotent ({@code CREATE OR REPLACE}).
 */
@Component
public class V6_20261207090000000__Add_marking_set_covers_function extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          """
          CREATE OR REPLACE FUNCTION marking_set_covers(holder text[], required text[])
          RETURNS boolean
          LANGUAGE sql STABLE PARALLEL SAFE AS $$
            SELECT NOT EXISTS (
              SELECT 1
              FROM unnest(COALESCE(required, '{}'::text[])) AS r(id)
              LEFT JOIN marking_definitions rd ON rd.marking_definition_id = r.id
              WHERE r.id <> ALL (COALESCE(holder, '{}'::text[]))
                AND NOT EXISTS (
                  SELECT 1
                  FROM marking_definitions hd
                  WHERE hd.marking_definition_id = ANY (COALESCE(holder, '{}'::text[]))
                    AND rd.marking_definition_id IS NOT NULL
                    AND hd.marking_definition_type = rd.marking_definition_type
                    AND hd.marking_definition_order >= rd.marking_definition_order)
            )
          $$;
          """);
    }
  }
}

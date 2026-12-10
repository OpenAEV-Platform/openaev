package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds {@code marking_allowed_levels()} and {@code marking_denied_levels()}: the {@code TYPE:ORDER}
 * levels defined in the tenants of the scope that the clearance in {@code app.current_markings}
 * covers, and those it does not. The read predicate of a table with levels calls them in an
 * uncorrelated sub-select, so Postgres runs them once per statement and each row is tested with an
 * array comparison instead of reading the definitions again.
 *
 * <p>Both decide each level with {@code is_marking_level_set_allowed}, so the rule stays in one
 * place. A level is listed only when it has the same answer in every tenant of the scope; a row
 * holding a level in neither list (its definition was deleted, or the tenants disagree) falls back
 * to {@code is_marking_level_set_allowed}.
 */
@Component
public class V6_20261210090200000__Add_marking_allowed_and_denied_level_functions
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(levelsFunction("marking_allowed_levels", ""));
      statement.execute(levelsFunction("marking_denied_levels", "NOT "));
    }
  }

  private static String levelsFunction(String name, String negation) {
    return """
        CREATE OR REPLACE FUNCTION %s()
        RETURNS text[]
        LANGUAGE sql STABLE PARALLEL SAFE AS $$
          WITH scope AS (
            SELECT unnest(string_to_array(
                     NULLIF(current_setting('app.current_tenants', true), ''), ',')) AS tenant)
          SELECT COALESCE(array_agg(l.level), '{}'::text[])
          FROM (SELECT DISTINCT d.marking_definition_type || ':' || d.marking_definition_order AS level
                FROM marking_definitions d
                WHERE d.tenant_id IN (SELECT tenant FROM scope)) AS l
          WHERE (SELECT bool_and(%sis_marking_level_set_allowed(ARRAY[l.level], s.tenant))
                 FROM scope s)
        $$;
        """
        .formatted(name, negation);
  }
}

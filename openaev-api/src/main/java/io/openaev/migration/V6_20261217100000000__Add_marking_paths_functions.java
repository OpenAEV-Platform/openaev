package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the SQL functions of the marking paths (ADR-027). A marking is stored as a JSON array of
 * paths, each path an array of marking ids (or frozen {@code TYPE:ORDER} levels): a reader sees the
 * row when they hold every marking of at least one path. {@code NULL} is unmarked; an empty array
 * is never stored. All are idempotent ({@code CREATE OR REPLACE}).
 *
 * <ul>
 *   <li>{@code marking_paths_merge(stored, added)}, on ids, and {@code
 *       marking_level_paths_merge(stored, added)}, on levels: the marking a row takes when the same
 *       data comes back under another one. The paths of both are kept, then a path is dropped when
 *       another one is lower or equal on every type ({@code marking_set_covers} / {@code
 *       marking_level_set_covers}); of two paths each covering the other, the one with the fewest
 *       entries, then the first by entries, is kept. So a lower marking replaces a higher one, a
 *       marking of another type is added as a path, and a higher one changes nothing. {@code NULL}
 *       on either side, or a path with no entry, gives {@code NULL}: unmarked is the lowest. Paths
 *       and entries are sorted in the {@code C} collation, as the application sorts them, so the
 *       same marking is always the same value.
 *   <li>{@code marking_level_paths_allowed(paths, allowed, denied, row_tenant_id)}: the read
 *       predicate of a table with level paths. The row is visible when it is unmarked or when one
 *       path is: all its levels in {@code allowed}, or none in {@code denied} and {@code
 *       is_marking_level_set_allowed} accepts them. A path with no level, never written, opens
 *       nothing: it is refused like a malformed value. {@code allowed} and {@code denied} are the
 *       lists of {@code marking_allowed_levels()} and {@code marking_denied_levels()}, computed
 *       once per statement by the caller.
 * </ul>
 */
@Component
public class V6_20261217100000000__Add_marking_paths_functions extends BaseJavaMigration {

  /** A merge function: {@code %1$s} its name, {@code %2$s} the cover test of two paths. */
  private static final String MERGE =
      """
      CREATE OR REPLACE FUNCTION %1$s(stored jsonb, added jsonb)
      RETURNS jsonb
      LANGUAGE sql STABLE STRICT PARALLEL SAFE AS $$
        WITH paths AS (
          SELECT DISTINCT ARRAY(
                   SELECT DISTINCT t.entry COLLATE "C"
                   FROM jsonb_array_elements_text(j.path) AS t(entry)
                   WHERE t.entry <> ''
                   ORDER BY 1) AS path
          FROM jsonb_array_elements(stored || added) AS j(path)),
        kept AS (
          SELECT p.path
          FROM paths p
          WHERE NOT EXISTS (
            SELECT 1
            FROM paths o
            WHERE o.path <> p.path
              AND %2$s(p.path, o.path)
              AND (NOT %2$s(o.path, p.path)
                   OR cardinality(o.path) < cardinality(p.path)
                   OR (cardinality(o.path) = cardinality(p.path)
                       AND array_to_string(o.path, ',') COLLATE "C"
                             < array_to_string(p.path, ',') COLLATE "C"))))
        SELECT CASE
                 WHEN EXISTS (SELECT 1 FROM paths WHERE cardinality(path) = 0) THEN NULL
                 ELSE (SELECT jsonb_agg(to_jsonb(path)
                                        ORDER BY cardinality(path),
                                                 array_to_string(path, ',') COLLATE "C")
                       FROM kept)
               END
      $$;
      """;

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(MERGE.formatted("marking_paths_merge", "marking_set_covers"));
      statement.execute(MERGE.formatted("marking_level_paths_merge", "marking_level_set_covers"));
      statement.execute(
          """
          CREATE OR REPLACE FUNCTION marking_level_paths_allowed(
            paths jsonb, allowed text[], denied text[], row_tenant_id text)
          RETURNS boolean
          LANGUAGE sql STABLE PARALLEL SAFE AS $$
            SELECT paths IS NULL OR EXISTS (
              SELECT 1
              FROM jsonb_array_elements(paths) AS j(path)
              CROSS JOIN LATERAL (
                SELECT ARRAY(SELECT jsonb_array_elements_text(j.path)) AS levels) AS l
              WHERE cardinality(l.levels) > 0
                AND NOT EXISTS (
                  SELECT 1 FROM unnest(l.levels) AS t
                  WHERE t = '' OR t IS NULL)
                AND (l.levels <@ allowed
                     OR (NOT l.levels && denied
                         AND is_marking_level_set_allowed(l.levels, row_tenant_id))))
          $$;
          """);
    }
  }
}

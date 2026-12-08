package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the SQL functions of the chained-run markings. All are idempotent ({@code CREATE OR
 * REPLACE}).
 *
 * <p>{@code marking_set_covers(holder, required)}, on marking ids: true when a reader holding
 * {@code holder} also holds every marking of {@code required}, once the holder is expanded downward
 * as a clearance is (TLP:RED covers TLP:AMBER covers TLP:GREEN: same definition type, an order
 * lower or equal to a held one). The state writer uses it to lower the marking of a value that two
 * producers of different restriction both found: the stored marking is replaced by the new one only
 * when the new one is strictly less restrictive, that is {@code marking_set_covers(stored, new) AND
 * NOT marking_set_covers(new, stored)}. Two markings of unrelated types cover each other in neither
 * direction, so the stored one is kept (fail-closed). An id that is no definition (deleted) only
 * covers itself. Marking ids are globally unique, so it joins no tenant.
 *
 * <p>The attack-path rows store their marking as frozen {@code TYPE:ORDER} levels ({@code
 * marking_levels}), so a simulation result never depends on a definition that may later be deleted:
 *
 * <ul>
 *   <li>{@code marking_level_set_covers(holder, required)} is the same test on levels, with no
 *       lookup: the attack-path writers lower a finding with it.
 *   <li>{@code is_marking_level_set_allowed(levels, row_tenant_id)} is the read predicate of a
 *       table with levels: every level must be covered by a definition of the clearance in {@code
 *       app.current_markings}, in the row's tenant (a clearance spans the tenants of a request, and
 *       a level, unlike an id, does not name its tenant), of the same type and an order at least as
 *       high. A level above every definition left of its type (the top one was deleted) is covered
 *       by the highest of them, and a level of a type with no definition left in the row's tenant
 *       covers nothing to hide: deleting a definition never hides a past result from everyone.
 * </ul>
 *
 * <p>A level is {@code TYPE:ORDER}; the type may itself hold a colon, so the order is the digits
 * after the last one.
 */
@Component
public class V6_20261207090000000__Add_marking_covers_and_level_functions
    extends BaseJavaMigration {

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
      statement.execute(
          """
          CREATE OR REPLACE FUNCTION marking_level_set_covers(holder text[], required text[])
          RETURNS boolean
          LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
            SELECT NOT EXISTS (
              SELECT 1
              FROM unnest(COALESCE(required, '{}'::text[])) AS r(level)
              WHERE NOT EXISTS (
                SELECT 1
                FROM unnest(COALESCE(holder, '{}'::text[])) AS h(level)
                WHERE substring(h.level FROM '^(.*):[0-9]+$')
                        = substring(r.level FROM '^(.*):[0-9]+$')
                  AND substring(h.level FROM ':([0-9]+)$')::int
                        >= substring(r.level FROM ':([0-9]+)$')::int)
            )
          $$;
          """);
      statement.execute(
          """
          CREATE OR REPLACE FUNCTION is_marking_level_set_allowed(levels text[], row_tenant_id text)
          RETURNS boolean
          LANGUAGE sql STABLE PARALLEL SAFE AS $$
            SELECT NOT EXISTS (
              SELECT 1
              FROM unnest(COALESCE(levels, '{}'::text[])) AS r(level)
              CROSS JOIN LATERAL (
                SELECT substring(r.level FROM '^(.*):[0-9]+$') AS type,
                       substring(r.level FROM ':([0-9]+)$')::int AS ord) AS p
              CROSS JOIN LATERAL (
                SELECT max(d.marking_definition_order) AS top
                FROM marking_definitions d
                WHERE d.tenant_id = row_tenant_id
                  AND d.marking_definition_type = p.type) AS t
              WHERE t.top IS NOT NULL
                AND NOT EXISTS (
                  SELECT 1
                  FROM marking_definitions hd
                  WHERE hd.tenant_id = row_tenant_id
                    AND hd.marking_definition_id = ANY (COALESCE(
                          string_to_array(
                            NULLIF(current_setting('app.current_markings', true), ''), ','),
                          '{}'::text[]))
                    AND hd.marking_definition_type = p.type
                    AND hd.marking_definition_order >= LEAST(p.ord, t.top))
            )
          $$;
          """);
    }
  }
}

package io.openaev.migration;

import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Payload drafts get a name, so the drafts of an action do not clash. Existing drafts of an action
 * are named "Draft from v1.0.0", then "Draft 2 from v1.0.0" for the next one from the same version;
 * a new action's draft takes the action name. Names are unique per payload, case ignored.
 */
@Component
public class V6_20261210100000000__Name_payload_drafts extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.executeUpdate(
          "ALTER TABLE payload_drafts ADD COLUMN IF NOT EXISTS payload_draft_name VARCHAR(255);");
      statement.executeUpdate(
          """
          UPDATE payload_drafts d SET payload_draft_name = named.name
          FROM (
            SELECT payload_draft_id,
              CASE
                WHEN payload_identity_id IS NULL THEN
                  COALESCE(
                    NULLIF(TRIM(LEFT(payload_draft_content::jsonb ->> 'action_name', 100)), ''),
                    'Untitled draft')
                ELSE
                  CASE WHEN rn = 1 THEN 'Draft' ELSE 'Draft ' || rn END
                  || COALESCE(' from v' || payload_draft_source_version, '')
              END AS name
            FROM (
              SELECT payload_draft_id, payload_identity_id, payload_draft_source_version,
                payload_draft_content,
                ROW_NUMBER() OVER (
                  PARTITION BY payload_identity_id, payload_draft_source_version
                  ORDER BY payload_draft_created_at, payload_draft_id) AS rn
              FROM payload_drafts
            ) numbered
          ) named
          WHERE d.payload_draft_id = named.payload_draft_id AND d.payload_draft_name IS NULL;
          """);
      statement.executeUpdate(
          "ALTER TABLE payload_drafts ALTER COLUMN payload_draft_name SET NOT NULL;");
      // One name per payload, case ignored; drafts of new actions belong to no payload yet.
      statement.executeUpdate(
          """
          CREATE UNIQUE INDEX IF NOT EXISTS uq_payload_drafts_name
            ON payload_drafts(payload_identity_id, LOWER(payload_draft_name))
            WHERE payload_identity_id IS NOT NULL;
          """);
    }
  }
}

package io.openaev.migration;

import static io.openaev.utils.catalog.SemanticVersion.ORDER;

import io.openaev.utils.MigrationTableLocks;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Data model of the payload approval: the approval columns and the active link of a draft on {@code
 * payloads}, the newest approved version on {@code payload_identities}, and the payload of a change
 * on {@code content_changes}. No existing status is rewritten: the catalogue values count as
 * approved. The unique index on a version becomes partial, so several drafts can share one.
 */
@Component
public class V6_20261230120000000__Add_payload_approval_data_model extends BaseJavaMigration {

  /** Statuses that count as approved: the catalogue values and APPROVED. */
  static final List<String> APPROVED_STATUSES =
      List.of("APPROVED", "UNVERIFIED", "VERIFIED", "DEPRECATED");

  @Override
  public void migrate(Context context) throws Exception {
    Connection connection = context.getConnection();
    MigrationTableLocks.runLocked(
        connection,
        "Payload approval columns",
        List.of("payloads", "payload_identities", "content_changes"),
        statement -> addColumns(statement));
    MigrationTableLocks.runLocked(
        connection,
        "Payload approval unique index",
        List.of("payloads"),
        statement -> replaceVersionIndex(statement));
    backfillLatestApproved(connection);
  }

  private static void addColumns(Statement statement) throws SQLException {
    statement.execute(
        """
        ALTER TABLE payloads
          ADD COLUMN IF NOT EXISTS payload_approved_by VARCHAR(255)
            REFERENCES users (user_id) ON DELETE SET NULL,
          ADD COLUMN IF NOT EXISTS payload_approved_at TIMESTAMPTZ,
          ADD COLUMN IF NOT EXISTS payload_rejection_reason TEXT,
          ADD COLUMN IF NOT EXISTS payload_needs_review BOOLEAN NOT NULL DEFAULT FALSE,
          ADD COLUMN IF NOT EXISTS payload_based_on VARCHAR(255)
            REFERENCES payloads (payload_id) ON DELETE SET NULL
        """);
    statement.execute(
        """
        ALTER TABLE payload_identities
          ADD COLUMN IF NOT EXISTS payload_identity_latest_approved_payload_id VARCHAR(255)
            REFERENCES payloads (payload_id) ON DELETE SET NULL
        """);
    statement.execute(
        """
        ALTER TABLE content_changes
          ADD COLUMN IF NOT EXISTS content_change_payload_id VARCHAR(255)
            REFERENCES payloads (payload_id) ON DELETE SET NULL
        """);
    statement.execute(
        "CREATE INDEX IF NOT EXISTS idx_payloads_approved_by ON payloads (payload_approved_by)");
    statement.execute(
        "CREATE INDEX IF NOT EXISTS idx_payloads_based_on ON payloads (payload_based_on)");
    statement.execute(
        "CREATE INDEX IF NOT EXISTS idx_payload_identities_latest_approved"
            + " ON payload_identities (payload_identity_latest_approved_payload_id)");
    statement.execute(
        "CREATE INDEX IF NOT EXISTS idx_content_changes_payload"
            + " ON content_changes (content_change_payload_id)");
  }

  private static void replaceVersionIndex(Statement statement) throws SQLException {
    statement.execute(
        "ALTER TABLE payloads DROP CONSTRAINT IF EXISTS payloads_identity_version_unique");
    statement.execute(
        """
        CREATE UNIQUE INDEX IF NOT EXISTS payloads_identity_version_unique
          ON payloads (payload_identity, payload_version)
          WHERE payload_status IS DISTINCT FROM 'DRAFT'
        """);
  }

  /**
   * Points each identity at its highest approved version. The order is semantic, which SQL cannot
   * do on text, so the rows are read and ordered here. {@code latest_version} is left as it is.
   */
  private static void backfillLatestApproved(Connection connection) throws Exception {
    Map<String, List<String[]>> approvedByIdentity = new HashMap<>();
    String select =
        "SELECT payload_identity, payload_id, payload_version FROM payloads"
            + " WHERE payload_status IN ("
            + String.join(", ", APPROVED_STATUSES.stream().map(s -> "?").toList())
            + ")";
    try (PreparedStatement statement = connection.prepareStatement(select)) {
      for (int i = 0; i < APPROVED_STATUSES.size(); i++) {
        statement.setString(i + 1, APPROVED_STATUSES.get(i));
      }
      try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
          approvedByIdentity
              .computeIfAbsent(rows.getString(1), identity -> new ArrayList<>())
              .add(new String[] {rows.getString(2), rows.getString(3)});
        }
      }
    }
    String update =
        "UPDATE payload_identities SET payload_identity_latest_approved_payload_id = ?"
            + " WHERE payload_identity_id = ?"
            + " AND payload_identity_latest_approved_payload_id IS NULL";
    try (PreparedStatement statement = connection.prepareStatement(update)) {
      for (Map.Entry<String, List<String[]>> entry : approvedByIdentity.entrySet()) {
        String latestId =
            entry.getValue().stream()
                .max(Comparator.comparing(row -> row[1], ORDER))
                .map(row -> row[0])
                .orElseThrow();
        statement.setString(1, latestId);
        statement.setString(2, entry.getKey());
        statement.addBatch();
      }
      statement.executeBatch();
    }
  }
}

package io.openaev.migration;

import io.openaev.migration.V6_20261117160000000__Convert_findings_to_identity.LockPolicy;
import io.openaev.migration.V6_20261117160000000__Convert_findings_to_identity.TableLock;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Removes the finding model replaced by locations and occurrences: the inject, field and labels
 * columns of {@code findings} and its old unique constraint, the {@code findings_assets}, {@code
 * findings_users} and {@code findings_teams} join tables with the search index trigger on {@code
 * findings_assets}, and the finding column of {@code phishing_results}.
 *
 * <p>First renames the finding filter keys the notification triggers store. Every drop is
 * catalog-only, committed at once under short table locks.
 */
@Component
public class V6_20261207100000000__Drop_legacy_finding_columns extends BaseJavaMigration {

  private final V6_20261117160000000__Convert_findings_to_identity conversion =
      new V6_20261117160000000__Convert_findings_to_identity();

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    Connection connection = context.getConnection();
    boolean autoCommit = connection.getAutoCommit();
    connection.setAutoCommit(false);
    try {
      renameNotificationFilterKeys(connection);
      connection.commit();
      dropLegacyModel(connection);
    } catch (Exception e) {
      connection.rollback();
      throw e;
    } finally {
      connection.setAutoCommit(autoCommit);
    }
  }

  // A finding has one asset and one user: the filter keys are now singular
  static void renameNotificationFilterKeys(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.executeUpdate(
          """
          UPDATE notification_triggers t
          SET notification_trigger_filters = jsonb_set(
              t.notification_trigger_filters,
              '{filters}',
              (SELECT jsonb_agg(
                        CASE f ->> 'key'
                          WHEN 'finding_assets' THEN jsonb_set(f, '{key}', '"finding_asset"')
                          WHEN 'finding_users' THEN jsonb_set(f, '{key}', '"finding_user"')
                          ELSE f
                        END
                        ORDER BY e.position)
               FROM jsonb_array_elements(t.notification_trigger_filters -> 'filters')
                    WITH ORDINALITY AS e(f, position)))
          WHERE t.notification_trigger_resource_type = 'FINDING'
            AND jsonb_typeof(t.notification_trigger_filters -> 'filters') = 'array'
            AND EXISTS (
                SELECT 1
                FROM jsonb_array_elements(t.notification_trigger_filters -> 'filters') f
                WHERE f ->> 'key' IN ('finding_assets', 'finding_users'))
          """);
    }
  }

  void dropLegacyModel(Connection connection) throws SQLException {
    // Dropping a join table also drops its foreign keys, which lock the tables they reference
    dropJoinTable(connection, "findings_assets", "assets");
    conversion.commitUnderLocks(
        connection,
        LockPolicy.DEFAULT,
        List.of(),
        "DROP FUNCTION IF EXISTS update_asset_updated_at_after_delete_finding()");
    dropJoinTable(connection, "findings_users", "users");
    dropJoinTable(connection, "findings_teams", "teams");
    if (columnExists(connection, "phishing_results", "phishing_result_finding")) {
      conversion.commitUnderLocks(
          connection,
          LockPolicy.DEFAULT,
          List.of(
              new TableLock("findings", "ACCESS EXCLUSIVE"),
              new TableLock("phishing_results", "ACCESS EXCLUSIVE")),
          "ALTER TABLE phishing_results DROP COLUMN IF EXISTS phishing_result_finding");
    }
    if (columnExists(connection, "findings", "finding_inject_id")
        || columnExists(connection, "findings", "finding_field")
        || columnExists(connection, "findings", "finding_labels")) {
      conversion.commitUnderLocks(
          connection,
          LockPolicy.DEFAULT,
          List.of(
              new TableLock("injects", "ACCESS EXCLUSIVE"),
              new TableLock("findings", "ACCESS EXCLUSIVE")),
          "ALTER TABLE findings DROP CONSTRAINT IF EXISTS unique_finding_constraint",
          "ALTER TABLE findings DROP COLUMN IF EXISTS finding_inject_id",
          "ALTER TABLE findings DROP COLUMN IF EXISTS finding_field",
          "ALTER TABLE findings DROP COLUMN IF EXISTS finding_labels");
    }
  }

  // A rerun after a partial run skips the tables already dropped: LOCK TABLE fails on them
  private void dropJoinTable(Connection connection, String table, String referencedTable)
      throws SQLException {
    if (!tableExists(connection, table)) {
      return;
    }
    conversion.commitUnderLocks(
        connection,
        LockPolicy.DEFAULT,
        List.of(
            new TableLock(referencedTable, "ACCESS EXCLUSIVE"),
            new TableLock("findings", "ACCESS EXCLUSIVE"),
            new TableLock(table, "ACCESS EXCLUSIVE")),
        "DROP TABLE IF EXISTS " + table);
  }

  private static boolean tableExists(Connection connection, String table) throws SQLException {
    return exists(connection, "SELECT to_regclass('" + table + "') IS NOT NULL");
  }

  private static boolean columnExists(Connection connection, String table, String column)
      throws SQLException {
    return exists(
        connection,
        "SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema ="
            + " current_schema() AND table_name = '"
            + table
            + "' AND column_name = '"
            + column
            + "')");
  }

  private static boolean exists(Connection connection, String query) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery(query)) {
      result.next();
      return result.getBoolean(1);
    }
  }
}

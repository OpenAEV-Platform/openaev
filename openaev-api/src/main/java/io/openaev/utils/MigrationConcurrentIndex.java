package io.openaev.utils;

import io.openaev.annotation.AllowRawJdbc;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Builds an index without blocking writes; the calling migration must run outside a transaction.
 */
@AllowRawJdbc(
    reason =
        "runs a Flyway migration step on the migration's own connection, as the classes of"
            + " io.openaev.migration do; it builds a schema object, which covers every tenant")
public final class MigrationConcurrentIndex {

  private MigrationConcurrentIndex() {}

  public static void create(Connection connection, String name, String target) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement statement = connection.createStatement()) {
      // An interrupted concurrent build leaves an invalid index that IF NOT EXISTS would keep.
      if (isInvalid(connection, name)) {
        statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + name);
      }
      statement.execute("CREATE INDEX CONCURRENTLY IF NOT EXISTS " + name + " ON " + target);
    }
  }

  private static boolean isInvalid(Connection connection, String name) throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT NOT i.indisvalid FROM pg_index i"
                + " JOIN pg_class c ON c.oid = i.indexrelid WHERE c.relname = ?")) {
      query.setString(1, name);
      try (ResultSet row = query.executeQuery()) {
        return row.next() && row.getBoolean(1);
      }
    }
  }
}

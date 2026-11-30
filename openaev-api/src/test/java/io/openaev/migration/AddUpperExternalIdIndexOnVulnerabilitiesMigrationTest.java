package io.openaev.migration;

import static io.openaev.migration.V6_20261130140000000__Add_upper_external_id_index_on_vulnerabilities.INDEX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;

// Not @Transactional: a concurrent build refuses a transaction, so it runs on its own connection.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Migration V6_20261130140000000: upper external id index on vulnerabilities")
class AddUpperExternalIdIndexOnVulnerabilitiesMigrationTest extends IntegrationTest {

  @Autowired private V6_20261130140000000__Add_upper_external_id_index_on_vulnerabilities migration;

  @Autowired private DataSource dataSource;

  private Connection connection;

  @BeforeEach
  void openConnection() throws SQLException {
    connection = dataSource.getConnection();
    connection.setAutoCommit(true);
  }

  @AfterEach
  void restoreIndex() throws SQLException {
    try {
      execute("RESET statement_timeout");
      execute("RESET enable_seqscan");
      migration.migrate(connection);
    } finally {
      connection.close();
    }
  }

  @Test
  @DisplayName("The migration does not ask Flyway for a wrapping transaction")
  void given_migration_should_runOutsideATransaction() {
    // Act + Assert
    assertThat(migration.canExecuteInTransaction()).isFalse();
  }

  @Test
  @DisplayName("A valid index is kept as it is by a second run")
  void given_validIndex_should_keepIt() throws SQLException {
    // Arrange
    long before = indexOid();

    // Act
    migration.migrate(connection);

    // Assert
    assertThat(indexOid()).as("the same index, not a rebuilt one").isEqualTo(before);
    assertThat(isValid()).isTrue();
  }

  @Test
  @DisplayName("An index left invalid by an interrupted concurrent build is built again")
  void given_invalidIndex_should_buildItAgain() throws SQLException {
    // Arrange: a write lock held by another transaction makes the concurrent build time out
    execute("DROP INDEX CONCURRENTLY IF EXISTS " + INDEX);
    try (Connection writer = dataSource.getConnection()) {
      writer.setAutoCommit(false);
      try (Statement statement = writer.createStatement()) {
        statement.execute("LOCK TABLE vulnerabilities IN ROW EXCLUSIVE MODE");
        execute("SET statement_timeout = '1s'");
        assertThatThrownBy(
                () ->
                    execute(
                        "CREATE INDEX CONCURRENTLY "
                            + INDEX
                            + " ON vulnerabilities (vulnerability_external_id)"))
            .isInstanceOf(SQLException.class);
        execute("RESET statement_timeout");
      } finally {
        writer.rollback();
      }
    }
    assertThat(isValid()).as("the interrupted build left an invalid index").isFalse();

    // Act
    migration.migrate(connection);

    // Assert
    assertThat(isValid()).isTrue();
    assertThat(definition()).contains("upper((vulnerability_external_id)::text), tenant_id)");
  }

  @Test
  @DisplayName("Both lookups by external id, with and without the tenant, can use the index")
  void given_lookupsByUpperExternalId_should_planAnIndexScan() throws SQLException {
    // Arrange: the table is empty in a test, so the planner is forbidden the sequential scan; the
    // expression of the index must then be the one the lookups compare, or no index scan exists
    execute("SET enable_seqscan = off");
    try {
      // Act + Assert: the predicates are the ones Hibernate emits for the two repository methods,
      // the tenant filter apart
      assertThat(plan("upper(v.vulnerability_external_id) IN ('CVE-1', 'CVE-2')")).contains(INDEX);
      assertThat(
              plan(
                  "upper(v.vulnerability_external_id) IN ('CVE-1', 'CVE-2')"
                      + " AND v.tenant_id = 'tenant'"))
          .contains(INDEX);
    } finally {
      execute("RESET enable_seqscan");
    }
  }

  // -- HELPERS --

  private String plan(String where) throws SQLException {
    StringBuilder plan = new StringBuilder();
    try (Statement statement = connection.createStatement();
        ResultSet rows =
            statement.executeQuery("EXPLAIN SELECT * FROM vulnerabilities v WHERE " + where)) {
      while (rows.next()) {
        plan.append(rows.getString(1)).append('\n');
      }
    }
    return plan.toString();
  }

  private void execute(String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private long indexOid() throws SQLException {
    return ((Number) single("SELECT CAST(CAST('" + INDEX + "' AS regclass) AS oid)")).longValue();
  }

  private boolean isValid() throws SQLException {
    return (Boolean)
        single(
            "SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid"
                + " WHERE c.relname = '"
                + INDEX
                + "'");
  }

  private String definition() throws SQLException {
    return (String) single("SELECT pg_get_indexdef(CAST('" + INDEX + "' AS regclass))");
  }

  private Object single(String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet row = statement.executeQuery(sql)) {
      assertThat(row.next()).as(sql).isTrue();
      return row.getObject(1);
    }
  }
}

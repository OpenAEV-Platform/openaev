package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.migration.V6_20261217100100000__Convert_chained_run_markings_to_paths.MarkingColumn;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Runs the conversion on a table of its own, shaped like the three marked columns before the
 * migration, so the shared schema is never left half converted. Not {@code @Transactional}: the
 * migration commits each range on its own autocommit connection.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Migration V6_20261217100100000: chained run markings become paths")
class ConvertChainedRunMarkingsToPathsMigrationTest extends IntegrationTest {

  private static final String TABLE = "marking_paths_migration_test";
  private static final MarkingColumn COLUMN =
      new MarkingColumn(TABLE, "marking_levels", "marking_levels_paths");

  /** One page a batch, a short lock timeout and no wait between retries. */
  private final V6_20261217100100000__Convert_chained_run_markings_to_paths migration =
      new V6_20261217100100000__Convert_chained_run_markings_to_paths(List.of(COLUMN), 1L, "1s", 0);

  @Autowired private DataSource dataSource;

  private Connection connection;

  @BeforeEach
  void createTableBeforeMigration() throws SQLException {
    connection = dataSource.getConnection();
    connection.setAutoCommit(true);
    execute("CREATE TABLE " + TABLE + " (id int PRIMARY KEY, marking_levels text[])");
  }

  @AfterEach
  void dropTable() throws SQLException {
    try {
      execute("DROP TABLE IF EXISTS " + TABLE);
    } finally {
      connection.close();
    }
  }

  @Nested
  @DisplayName("Conversion")
  class Conversion {

    @Test
    @DisplayName(
        "a stored marking becomes its only path, sorted and distinct; an empty one becomes unmarked")
    void given_flatMarkings_should_becomeOnePathEach() throws Exception {
      // Arrange
      insert(1, "{TLP:4}");
      insert(2, "{TLP:4,PAP:3,TLP:4}");
      insert(3, "{}");
      insert(4, "{\"\"}");
      insert(5, null);

      // Act
      migration.migrate(contextOn(connection));

      // Assert
      assertThat(markingOf(1)).isEqualTo("[[\"TLP:4\"]]");
      assertThat(markingOf(2)).isEqualTo("[[\"PAP:3\", \"TLP:4\"]]");
      assertThat(markingOf(3)).isNull();
      assertThat(markingOf(4)).isNull();
      assertThat(markingOf(5)).isNull();
    }

    @Test
    @DisplayName("the column ends as jsonb, with no temporary column, trigger or function left")
    void given_pendingTable_should_endWithTheJsonbColumnOnly() throws Exception {
      // Arrange
      insert(1, "{TLP:4}");

      // Act
      migration.migrate(contextOn(connection));

      // Assert
      assertThat(udtName("marking_levels")).isEqualTo("jsonb");
      assertThat(udtName("marking_levels_paths")).isNull();
      assertThat(count("SELECT count(*) FROM pg_trigger WHERE tgname = 'trg_marking_levels_paths'"))
          .isZero();
      assertThat(
              count(
                  "SELECT count(*) FROM pg_proc WHERE proname IN"
                      + " ('marking_array_to_paths', 'marking_array_to_paths_trigger')"))
          .isZero();
    }
  }

  @Nested
  @DisplayName("Resume")
  class Resume {

    @Test
    @DisplayName("a run stopped after the walk started keeps the rows filled and fills the others")
    void given_partlyFilledTable_should_fillOnlyTheRowsLeft() throws Exception {
      // Arrange
      insert(1, "{TLP:4}");
      insert(2, "{PAP:3}");
      execute("ALTER TABLE " + TABLE + " ADD COLUMN marking_levels_paths jsonb");
      execute("UPDATE " + TABLE + " SET marking_levels_paths = '[[\"TLP:4\"]]' WHERE id = 1");

      // Act
      migration.migrate(contextOn(connection));

      // Assert
      assertThat(markingOf(1)).isEqualTo("[[\"TLP:4\"]]");
      assertThat(markingOf(2)).isEqualTo("[[\"PAP:3\"]]");
    }

    @Test
    @DisplayName("running it again on a converted table changes nothing")
    void given_convertedTable_should_rerunWithoutChange() throws Exception {
      // Arrange
      insert(1, "{TLP:4}");
      migration.migrate(contextOn(connection));

      // Act
      migration.migrate(contextOn(connection));

      // Assert
      assertThat(udtName("marking_levels")).isEqualTo("jsonb");
      assertThat(markingOf(1)).isEqualTo("[[\"TLP:4\"]]");
    }
  }

  private void insert(int id, String marking) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            "INSERT INTO " + TABLE + " (id, marking_levels) VALUES (?, CAST(? AS text[]))")) {
      statement.setInt(1, id);
      statement.setString(2, marking);
      statement.executeUpdate();
    }
  }

  private String markingOf(int id) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            "SELECT marking_levels::text FROM " + TABLE + " WHERE id = ?")) {
      statement.setInt(1, id);
      try (ResultSet row = statement.executeQuery()) {
        row.next();
        return row.getString(1);
      }
    }
  }

  private String udtName(String column) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            "SELECT udt_name FROM information_schema.columns"
                + " WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?")) {
      statement.setString(1, TABLE);
      statement.setString(2, column);
      try (ResultSet row = statement.executeQuery()) {
        return row.next() ? row.getString(1) : null;
      }
    }
  }

  private long count(String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet row = statement.executeQuery(sql)) {
      row.next();
      return row.getLong(1);
    }
  }

  private void execute(String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}

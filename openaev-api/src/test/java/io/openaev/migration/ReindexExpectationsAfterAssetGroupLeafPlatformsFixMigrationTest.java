package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import org.hibernate.Session;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The migration dropping the {@code expectation-inject} indexing cursor so the engine driver
 * rebuilds the expectation index with the asset-group leaf platforms. Rows are seeded and read over
 * the session connection, as Flyway runs the migration; the test transaction rolls them back.
 */
@Transactional
@DisplayName("Migration V6_20261207080000000: reindex expectations after the asset-group fix")
class ReindexExpectationsAfterAssetGroupLeafPlatformsFixMigrationTest extends IntegrationTest {

  private static final String EXPECTATION_MODEL = "expectation-inject";
  private static final String OTHER_MODEL = "asset";
  private static final Instant CURSOR = Instant.parse("2026-12-01T12:00:00Z");

  @Autowired
  private V6_20261207080000000__Reindex_expectations_after_asset_group_leaf_platforms_fix
      migration;

  @Test
  @DisplayName("Drops the expectation cursor only, a rerun is a no-op")
  void given_expectationAndOtherCursors_should_dropTheExpectationCursorOnly() {
    // Arrange
    putCursor(EXPECTATION_MODEL);
    putCursor(OTHER_MODEL);

    // Act
    runMigration();
    runMigration();

    // Assert
    assertThat(hasCursor(EXPECTATION_MODEL)).isFalse();
    assertThat(hasCursor(OTHER_MODEL)).isTrue();
  }

  private void execute(String sql, Object... parameters) {
    entityManager
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < parameters.length; index++) {
                  statement.setObject(index + 1, parameters[index]);
                }
                statement.executeUpdate();
              }
            });
  }

  private void putCursor(String model) {
    execute("DELETE FROM indexing_status WHERE indexing_status_type = ?", model);
    execute(
        "INSERT INTO indexing_status (indexing_status_type, indexing_status_indexing_date)"
            + " VALUES (?, ?)",
        model,
        Timestamp.from(CURSOR));
  }

  private boolean hasCursor(String model) {
    boolean[] found = new boolean[1];
    entityManager
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement(
                      "SELECT 1 FROM indexing_status WHERE indexing_status_type = ?")) {
                statement.setString(1, model);
                try (ResultSet resultSet = statement.executeQuery()) {
                  found[0] = resultSet.next();
                }
              }
            });
    return found[0];
  }

  private void runMigration() {
    entityManager
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try {
                migration.migrate(contextOn(connection));
              } catch (Exception e) {
                throw new RuntimeException(e);
              }
            });
  }
}

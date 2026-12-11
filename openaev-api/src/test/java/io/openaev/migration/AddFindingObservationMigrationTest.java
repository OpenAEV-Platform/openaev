package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies the observation columns: present after the migration, active by default for the rows
 * already written, and a rerun changes nothing. Run over the session connection; the test
 * transaction ({@code @Transactional}) rolls it back.
 */
@Transactional
@DisplayName("Migration V6_20261209100000000: add the finding observation")
class AddFindingObservationMigrationTest extends IntegrationTest {

  @Autowired private V6_20261209100000000__Add_finding_observation migration;

  @Test
  @DisplayName("Given the columns should keep them with an active default, a rerun is a no-op")
  void given_theColumns_should_keepThemWithAnActiveDefault() {
    // Act
    runMigration();
    runMigration();

    // Assert
    assertThat(columnDefault("findings", "finding_observation")).contains("ACTIVE");
    assertThat(columnDefault("finding_occurrences", "finding_occurrence_observation"))
        .contains("ACTIVE");
    assertThat(columnType("finding_occurrences", "finding_occurrence_observed_at"))
        .isEqualTo("timestamp with time zone");
  }

  private void runMigration() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private String columnDefault(String table, String column) {
    return columnAttribute("column_default", table, column);
  }

  private String columnType(String table, String column) {
    return columnAttribute("data_type", table, column);
  }

  private String columnAttribute(String attribute, String table, String column) {
    String[] value = new String[1];
    withConnection(
        entityManager,
        connection -> {
          try (var statement =
              connection.prepareStatement(
                  "SELECT "
                      + attribute
                      + " FROM information_schema.columns"
                      + " WHERE table_name = ? AND column_name = ?")) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (var resultSet = statement.executeQuery()) {
              value[0] = resultSet.next() ? resultSet.getString(1) : null;
            }
          }
        });
    return value[0];
  }
}

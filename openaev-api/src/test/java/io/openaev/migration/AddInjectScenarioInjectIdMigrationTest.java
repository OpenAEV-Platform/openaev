package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** The test transaction rolls the column changes back. */
@Transactional
@DisplayName("Migration V6_20261228190000000: add the scenario inject id of the injects")
class AddInjectScenarioInjectIdMigrationTest extends IntegrationTest {

  @Autowired private V6_20261228190000000__Add_inject_scenario_inject_id migration;

  @Test
  @DisplayName("Given injects without the column should add it nullable, a rerun is a no-op")
  void given_injectsWithoutTheColumn_should_addItNullable() {
    // Arrange
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE injects DROP COLUMN inject_scenario_inject_id");
          }
        });

    // Act
    runMigration();
    runMigration();

    // Assert
    String[] nullable = new String[1];
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement();
              var resultSet =
                  statement.executeQuery(
                      "SELECT is_nullable FROM information_schema.columns"
                          + " WHERE table_schema = current_schema() AND table_name = 'injects'"
                          + " AND column_name = 'inject_scenario_inject_id'")) {
            nullable[0] = resultSet.next() ? resultSet.getString(1) : null;
          }
        });
    assertThat(nullable[0]).isEqualTo("YES");
  }

  private void runMigration() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }
}

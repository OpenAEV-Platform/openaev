package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static io.openaev.migration.V6_20261211120000000__Unique_marking_definition_order_per_type.OLD_INDEX;
import static io.openaev.migration.V6_20261211120000000__Unique_marking_definition_order_per_type.UNIQUE_INDEX;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starts from the indexes before the migration (the non-unique one only), so two definitions can
 * share a type and order; the test transaction rolls the indexes and rows back.
 */
@Transactional
@DisplayName("Migration V6_20261211120000000: unique marking definition order per type")
class UniqueMarkingDefinitionOrderPerTypeMigrationTest extends IntegrationTest {

  @Autowired private V6_20261211120000000__Unique_marking_definition_order_per_type migration;

  @BeforeEach
  void restoreIndexesBeforeTheMigration() {
    execute("DROP INDEX IF EXISTS " + UNIQUE_INDEX);
    execute(
        "CREATE INDEX IF NOT EXISTS "
            + OLD_INDEX
            + " ON marking_definitions (marking_definition_type, marking_definition_order,"
            + " tenant_id)");
  }

  @Test
  @DisplayName("Given no shared type and order should make them unique, a rerun is a no-op")
  void given_noSharedTypeAndOrder_should_createTheUniqueIndex() {
    // Arrange
    String type = uniqueType();
    seed(type, 1);
    seed(type, 2);

    // Act
    runMigration();
    runMigration();

    // Assert
    assertThat(indexExists(UNIQUE_INDEX)).isTrue();
    assertThat(indexExists(OLD_INDEX)).isFalse();
  }

  @Test
  @DisplayName("Given two definitions sharing a type and order should keep both and the old index")
  void given_sharedTypeAndOrder_should_keepRowsAndSkipTheUniqueIndex() {
    // Arrange
    String type = uniqueType();
    seed(type, 1);
    seed(type.toLowerCase(), 1);

    // Act
    runMigration();

    // Assert
    assertThat(indexExists(UNIQUE_INDEX)).isFalse();
    assertThat(indexExists(OLD_INDEX)).isTrue();
    assertThat(countAtOrder(type, 1)).isEqualTo(2);
  }

  private static String uniqueType() {
    return "ZZMIG" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
  }

  private void seed(String type, int order) {
    execute(
        "INSERT INTO marking_definitions (marking_definition_id, marking_definition_type,"
            + " marking_definition_definition, marking_definition_color, marking_definition_order,"
            + " marking_definition_protected, marking_definition_created_at,"
            + " marking_definition_updated_at, tenant_id)"
            + " VALUES ('%s', '%s', '%s', '#FFFFFF', %d, false, now(), now(), '%s')",
        UUID.randomUUID(),
        type,
        type + ":" + UUID.randomUUID().toString().substring(0, 8),
        order,
        Tenant.DEFAULT_TENANT_UUID);
  }

  private boolean indexExists(String name) {
    return queryInt("SELECT count(*) FROM pg_indexes WHERE indexname = '%s'", name) == 1;
  }

  private int countAtOrder(String type, int order) {
    return queryInt(
        "SELECT count(*) FROM marking_definitions WHERE LOWER(marking_definition_type) = LOWER('%s')"
            + " AND marking_definition_order = %d",
        type, order);
  }

  private int queryInt(String sql, Object... args) {
    int[] value = new int[1];
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement();
              var resultSet = statement.executeQuery(sql.formatted(args))) {
            resultSet.next();
            value[0] = resultSet.getInt(1);
          }
        });
    return value[0];
  }

  private void runMigration() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private void execute(String sql, Object... args) {
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.execute(sql.formatted(args));
          }
        });
  }
}

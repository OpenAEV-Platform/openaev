package io.openaev.migration;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;

/** Not {@code @Transactional}: the migration commits one range at a time. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Migration V6_20261214120000000: asset group expectations from their assets")
class RecomputeAssetGroupExpectationsMigrationTest extends IntegrationTest {

  private static final String SEED = "recompute-asset-group-expectations";

  private final V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets small =
      new V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets(
          1L, (connection, table) -> Mockito.mock(WalLagPacer.class));

  @Autowired
  private V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets migration;

  @Autowired private DataSource dataSource;

  private Connection connection;
  private String inject;
  private String group;
  private final List<String> assets = new ArrayList<>();

  @BeforeEach
  void seedInjectAndGroup() throws SQLException {
    connection = dataSource.getConnection();
    connection.setAutoCommit(true);
    inject = UUID.randomUUID().toString();
    execute(
        "INSERT INTO injects (inject_id, inject_title, inject_all_teams, inject_enabled,"
            + " inject_depends_duration, tenant_id) VALUES ('"
            + inject
            + "', '"
            + SEED
            + "', false, true, 0, '"
            + DEFAULT_TENANT_UUID
            + "')");
    group = UUID.randomUUID().toString();
    execute(
        "INSERT INTO asset_groups (asset_group_id, asset_group_name, asset_group_created_at,"
            + " asset_group_updated_at, tenant_id) VALUES ('"
            + group
            + "', '"
            + SEED
            + "', now(), now(), '"
            + DEFAULT_TENANT_UUID
            + "')");
  }

  @AfterEach
  void removeSeed() throws SQLException {
    try {
      execute("DELETE FROM injects_expectations WHERE inject_id = '" + inject + "'");
      execute("DELETE FROM injects WHERE inject_id = '" + inject + "'");
      execute("DELETE FROM asset_groups WHERE asset_group_id = '" + group + "'");
      for (String asset : assets) {
        execute("DELETE FROM assets WHERE asset_id = '" + asset + "'");
      }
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
  @DisplayName(
      "A direct VULNERABLE verdict on a group row is dropped and the group follows its assets")
  void given_directVerdictOnGroup_should_dropItAndRecomputeFromAssets() throws SQLException {
    // Arrange: both assets not vulnerable, the group row carries a legacy vulnerable verdict
    String groupRow = seedExpectation(null, false, 0.0);
    seedResult(groupRow, "Vulnerable", 0.0);
    seedExpectation(seedAsset(), false, 100.0);
    seedExpectation(seedAsset(), false, 100.0);

    // Act
    small.migrate(connection);

    // Assert
    assertThat(resultCount(groupRow)).isZero();
    assertThat(score(groupRow)).isEqualTo(100.0);
  }

  @Test
  @DisplayName("A group row stored from part of its assets is recomputed from all of them")
  void given_partialGroupScore_should_recomputeFromAllAssets() throws SQLException {
    // Arrange: validated on every asset, one failed, the stored score says success
    String groupRow = seedExpectation(null, false, 100.0);
    seedExpectation(seedAsset(), false, 100.0);
    seedExpectation(seedAsset(), false, 0.0);

    // Act
    small.migrate(connection);

    // Assert
    assertThat(score(groupRow)).isEqualTo(0.0);
  }

  @Test
  @DisplayName("A group validated on one asset succeeds when one asset succeeds")
  void given_groupValidatedOnOneAsset_should_succeedOnOneSuccess() throws SQLException {
    // Arrange
    String groupRow = seedExpectation(null, true, 0.0);
    seedExpectation(seedAsset(), true, 100.0);
    seedExpectation(seedAsset(), true, 0.0);

    // Act
    small.migrate(connection);

    // Assert
    assertThat(score(groupRow)).isEqualTo(100.0);
  }

  @Test
  @DisplayName("A group whose assets are all untested is left as it is")
  void given_onlyUntestedAssets_should_keepGroupScore() throws SQLException {
    // Arrange
    String groupRow = seedExpectation(null, false, 0.0);
    String untested = seedExpectation(seedAsset(), false, null);
    seedResult(untested, "Untested: never ran", null);

    // Act
    small.migrate(connection);

    // Assert
    assertThat(score(groupRow)).isEqualTo(0.0);
  }

  private String seedAsset() throws SQLException {
    String asset = UUID.randomUUID().toString();
    execute(
        "INSERT INTO assets (asset_id, asset_name, asset_type) VALUES ('"
            + asset
            + "', '"
            + SEED
            + "', 'Endpoint')");
    assets.add(asset);
    return asset;
  }

  /** A VULNERABILITY row of the group: the group row itself when {@code asset} is null. */
  private String seedExpectation(String asset, boolean validatedOnOne, Double score)
      throws SQLException {
    String id = UUID.randomUUID().toString();
    execute(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id, asset_group_id,"
            + " asset_id, inject_expectation_type, inject_expectation_group,"
            + " inject_expectation_score, inject_expectation_expected_score,"
            + " inject_expiration_time) VALUES ('"
            + id
            + "', '"
            + inject
            + "', '"
            + group
            + "', "
            + (asset == null ? "NULL" : "'" + asset + "'")
            + ", 'VULNERABILITY', "
            + validatedOnOne
            + ", "
            + score
            + ", 100, 3600)");
    return id;
  }

  private void seedResult(String expectation, String result, Double score) throws SQLException {
    execute(
        "INSERT INTO inject_expectation_results (inject_expectation_result_id,"
            + " inject_expectation_result_result, inject_expectation_result_score,"
            + " inject_expectation_result_source_id, inject_expectation_result_inject_expectation_id)"
            + " VALUES ('"
            + UUID.randomUUID()
            + "', '"
            + result
            + "', "
            + score
            + ", 'nuclei', '"
            + expectation
            + "')");
  }

  private Double score(String expectation) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT inject_expectation_score FROM injects_expectations"
                    + " WHERE inject_expectation_id = '"
                    + expectation
                    + "'")) {
      result.next();
      double value = result.getDouble(1);
      return result.wasNull() ? null : value;
    }
  }

  private long resultCount(String expectation) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT count(*) FROM inject_expectation_results"
                    + " WHERE inject_expectation_result_inject_expectation_id = '"
                    + expectation
                    + "'")) {
      result.next();
      return result.getLong(1);
    }
  }

  private void execute(String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}

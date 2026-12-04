package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.awaitLockConflict;
import static io.openaev.migration.MigrationTestHelper.backendPid;
import static io.openaev.migration.MigrationTestHelper.execute;
import static io.openaev.migration.MigrationTestHelper.read;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.openaev.IntegrationTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The migration against a platform on the earlier version reading {@code injectors}, each on its
 * own connection, in a schema of its own: the shared test database is never changed.
 */
@DisplayName("Migration V6_20261202180000000: injector contracts sync marker, concurrent reads")
class AddContractsSyncMarkerMigrationConcurrencyTest extends IntegrationTest {

  private static final String SCHEMA = "injector_sync_marker_lock";

  @Autowired private V6_20261202180000000__Add_contracts_sync_marker_to_injectors migration;
  @Autowired private DataSource dataSource;

  private JdbcTemplate jdbc;

  @BeforeEach
  void createSchema() {
    jdbc = new JdbcTemplate(dataSource);
    dropSchema();
    jdbc.execute("CREATE SCHEMA " + SCHEMA);
    jdbc.execute(
        "CREATE TABLE "
            + SCHEMA
            + ".injectors (injector_id VARCHAR(255), tenant_id VARCHAR(255),"
            + " PRIMARY KEY (injector_id, tenant_id))");
  }

  @AfterEach
  void dropSchema() {
    jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
  }

  private Connection connection() throws SQLException {
    Connection connection = dataSource.getConnection();
    execute(connection, "SET search_path TO " + SCHEMA);
    return connection;
  }

  // The pool keeps the connection: its search path goes back to the default, outside any
  // transaction, so a rollback cannot undo the reset.
  private static void release(Connection connection) throws SQLException {
    if (!connection.getAutoCommit()) {
      connection.rollback();
      connection.setAutoCommit(true);
    }
    execute(connection, "RESET search_path");
  }

  private boolean columnExists(String column) {
    Long count =
        jdbc.queryForObject(
            "SELECT count(*) FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name = 'injectors' AND column_name = ?",
            Long.class,
            SCHEMA,
            column);
    return count != null && count == 1;
  }

  @Test
  @DisplayName(
      "Given the platform holds injectors, should let other reads through, then add the columns")
  void given_platformHoldsInjectors_should_notQueueOtherReadsThenAddTheColumns() throws Exception {
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try (Connection registration = connection();
        Connection page = connection();
        Connection upgrade = connection()) {
      registration.setAutoCommit(false);
      page.setAutoCommit(false);
      try {
        // -- ARRANGE --: a registration of the earlier version has read injectors.
        read(registration, "injectors");
        int upgradePid = backendPid(upgrade);
        Future<?> migrating = pool.submit(() -> MigrationTestHelper.migrate(migration, upgrade));
        awaitLockConflict(jdbc, upgradePid);

        // -- ACT & ASSERT --: another session reads injectors without waiting behind it.
        execute(page, "SET LOCAL lock_timeout = '100ms'");
        assertThatCode(() -> read(page, "injectors"))
            .as("the migration must not queue the platform's reads of injectors")
            .doesNotThrowAnyException();
        page.commit();
        registration.commit();
        migrating.get(60, SECONDS);
      } finally {
        release(registration);
        release(page);
        release(upgrade);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(columnExists("injector_contracts_hash")).isTrue();
    assertThat(columnExists("injector_contracts_synced_at")).isTrue();
  }

  @Test
  @DisplayName("Given the columns already exist, should succeed without changing them")
  void given_columnsAlreadyExist_should_succeed() throws Exception {
    // -- ARRANGE --
    jdbc.execute(
        "ALTER TABLE "
            + SCHEMA
            + ".injectors ADD COLUMN injector_contracts_hash VARCHAR(64),"
            + " ADD COLUMN injector_contracts_synced_at TIMESTAMP WITH TIME ZONE");

    // -- ACT --
    try (Connection upgrade = connection()) {
      try {
        MigrationTestHelper.migrate(migration, upgrade);
      } finally {
        release(upgrade);
      }
    }

    // -- ASSERT --
    assertThat(columnExists("injector_contracts_hash")).isTrue();
    assertThat(columnExists("injector_contracts_synced_at")).isTrue();
  }
}

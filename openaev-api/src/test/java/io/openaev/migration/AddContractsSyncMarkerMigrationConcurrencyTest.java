package io.openaev.migration;

import static io.openaev.migration.MigrationSessions.awaitLockConflict;
import static io.openaev.migration.MigrationSessions.backendPid;
import static io.openaev.migration.MigrationSessions.columnExists;
import static io.openaev.migration.MigrationSessions.execute;
import static io.openaev.migration.MigrationSessions.read;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.openaev.IntegrationTest;
import java.sql.Connection;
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
 * The migration against a platform on the earlier version that reads {@code injectors} during a
 * rolling upgrade (an injector registration), on the real database with one connection each. The
 * columns it adds are dropped before each test and added back after it.
 */
@DisplayName("Migration V6_20261202180000000: injector contracts sync marker, concurrent reads")
class AddContractsSyncMarkerMigrationConcurrencyTest extends IntegrationTest {

  private static final String HASH_COLUMN = "injector_contracts_hash";
  private static final String SYNCED_AT_COLUMN = "injector_contracts_synced_at";

  @Autowired private V6_20261202180000000__Add_contracts_sync_marker_to_injectors migration;
  @Autowired private DataSource dataSource;

  private JdbcTemplate jdbc;

  @BeforeEach
  void dropMarker() {
    jdbc = new JdbcTemplate(dataSource);
    jdbc.execute(
        "ALTER TABLE injectors DROP COLUMN IF EXISTS "
            + HASH_COLUMN
            + ", DROP COLUMN IF EXISTS "
            + SYNCED_AT_COLUMN);
  }

  @AfterEach
  void restoreMarker() {
    jdbc.execute(
        "ALTER TABLE injectors ADD COLUMN IF NOT EXISTS "
            + HASH_COLUMN
            + " VARCHAR(64), ADD COLUMN IF NOT EXISTS "
            + SYNCED_AT_COLUMN
            + " TIMESTAMP WITH TIME ZONE");
  }

  @Test
  @DisplayName(
      "Given the platform holds injectors, should let other reads through, then add the columns")
  void given_platformHoldsInjectors_should_notQueueOtherReadsThenAddTheColumns() throws Exception {
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try (Connection registration = dataSource.getConnection();
        Connection page = dataSource.getConnection();
        Connection upgrade = dataSource.getConnection()) {
      registration.setAutoCommit(false);
      page.setAutoCommit(false);
      try {
        // Arrange: a registration of the earlier version has read injectors, the migration starts.
        read(registration, "injectors");
        int upgradePid = backendPid(upgrade);
        Future<?> migrating = pool.submit(() -> MigrationSessions.migrate(migration, upgrade));
        awaitLockConflict(jdbc, upgradePid);

        // Act and Assert: another session reads injectors without waiting behind the migration.
        execute(page, "SET LOCAL lock_timeout = '100ms'");
        assertThatCode(() -> read(page, "injectors"))
            .as("the migration must not queue the platform's reads of injectors")
            .doesNotThrowAnyException();
        page.commit();
        registration.commit();
        migrating.get(60, SECONDS);
      } finally {
        registration.rollback();
        page.rollback();
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(columnExists(jdbc, "injectors", HASH_COLUMN)).isTrue();
    assertThat(columnExists(jdbc, "injectors", SYNCED_AT_COLUMN)).isTrue();
  }

  @Test
  @DisplayName("Given the columns already exist, should succeed without changing them")
  void given_columnsAlreadyExist_should_succeed() throws Exception {
    restoreMarker();
    try (Connection upgrade = dataSource.getConnection()) {
      MigrationSessions.migrate(migration, upgrade);
    }
    assertThat(columnExists(jdbc, "injectors", HASH_COLUMN)).isTrue();
    assertThat(columnExists(jdbc, "injectors", SYNCED_AT_COLUMN)).isTrue();
  }
}

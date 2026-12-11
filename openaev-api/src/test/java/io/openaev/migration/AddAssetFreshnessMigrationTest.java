package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.compact;
import static io.openaev.migration.MigrationTestHelper.execute;
import static io.openaev.migration.MigrationTestHelper.migrate;
import static io.openaev.migration.V6_20261121170000000__Add_asset_freshness.INDEX;
import static io.openaev.migration.V6_20261121170000000__Add_asset_freshness.UNKNOWN_DENSITY_PAGES_PER_BATCH;
import static io.openaev.migration.V6_20261121170000000__Add_asset_freshness.pagesPerBatch;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.openaev.IntegrationTest;
import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Not {@code @Transactional}: the migration commits one range at a time and builds its index
 * concurrently, so each test seeds on its own autocommit connection and {@code @AfterEach} removes
 * the seeded rows and runs the migration once more, so the shared database ends with both columns
 * and a valid index.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Migration V6_20261121170000000: add asset freshness")
class AddAssetFreshnessMigrationTest extends IntegrationTest {

  private static final String SEED = "asset-freshness-migration";
  private static final Instant OLDEST = Instant.parse("2026-11-18T08:00:00Z");
  private static final Instant LATEST = Instant.parse("2026-11-20T08:00:00Z");
  private static final Instant STAMPED = Instant.parse("2026-01-01T00:00:00Z");

  /**
   * The statement the migration ran in one transaction before it was walked in ranges: the oracle
   * the walk must agree with.
   */
  private static final String SINGLE_UPDATE =
      "UPDATE assets a SET asset_last_seen = s.last_seen, asset_last_seen_source = 'agent'"
          + " FROM (SELECT agent_asset, max(agent_last_seen) AS last_seen FROM agents"
          + " WHERE agent_last_seen IS NOT NULL GROUP BY agent_asset) s"
          + " WHERE s.agent_asset = a.asset_id AND a.asset_last_seen IS NULL";

  /** One page a batch, no pause, a short lock timeout: deterministic and fast for tests. */
  private final V6_20261121170000000__Add_asset_freshness small =
      new V6_20261121170000000__Add_asset_freshness(1L, 0, "200ms", 50);

  @Autowired private V6_20261121170000000__Add_asset_freshness migration;
  @Autowired private DataSource dataSource;

  private Connection connection;
  private final List<String> seededAssets = new ArrayList<>();

  @BeforeEach
  void openConnection() throws SQLException {
    connection = dataSource.getConnection();
    connection.setAutoCommit(true);
  }

  @AfterEach
  void removeSeedAndRestoreSchema() throws Exception {
    try {
      for (String asset : seededAssets) {
        execute(connection, "DELETE FROM agents WHERE agent_asset = '" + asset + "'");
        execute(connection, "DELETE FROM assets WHERE asset_id = '" + asset + "'");
      }
      seededAssets.clear();
      migrate(migration, connection);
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

  @Nested
  @DisplayName("Backfill")
  class Backfill {

    @Test
    @DisplayName(
        "An unstamped asset takes the latest heartbeat of its agents, one with no agent or no"
            + " heartbeat stays unstamped, a stamped one is untouched, a rerun changes nothing")
    void given_assets_should_takeTheLatestHeartbeatOfTheirAgents() throws Exception {
      // Arrange
      String severalAgents = seedAsset();
      seedAgent(severalAgents, OLDEST);
      seedAgent(severalAgents, LATEST);
      seedAgent(severalAgents, null);
      String noAgent = seedAsset();
      String neverSeen = seedAsset();
      seedAgent(neverSeen, null);
      String alreadyStamped = seedAsset();
      seedAgent(alreadyStamped, LATEST);
      execute(
          connection,
          "UPDATE assets SET asset_last_seen = '"
              + STAMPED
              + "', asset_last_seen_source = 'collector' WHERE asset_id = '"
              + alreadyStamped
              + "'");

      // Act
      migrate(small, connection);
      migrate(small, connection);

      // Assert
      assertThat(lastSeen(severalAgents)).isEqualTo(LATEST + "/agent");
      assertThat(lastSeen(noAgent)).isEqualTo("null/null");
      assertThat(lastSeen(neverSeen)).isEqualTo("null/null");
      assertThat(lastSeen(alreadyStamped)).isEqualTo(STAMPED + "/collector");
    }

    @Test
    @DisplayName("Walked page by page, the end state is the one of the single UPDATE")
    void given_manyAssets_should_endAsTheSingleUpdate() throws Exception {
      // Arrange: assets spread over several pages, half of them with agents
      List<String> assets = new ArrayList<>();
      for (int i = 0; i < 300; i++) {
        String asset = seedAsset();
        assets.add(asset);
        if (i % 2 == 0) {
          seedAgent(asset, OLDEST.plusSeconds(i));
          seedAgent(asset, i % 3 == 0 ? null : LATEST.plusSeconds(i));
        }
      }
      execute(
          connection,
          "UPDATE assets SET asset_last_seen = '"
              + STAMPED
              + "', asset_last_seen_source = 'collector' WHERE asset_id = '"
              + assets.get(4)
              + "'");
      Map<String, String> unstamped = snapshot(assets);

      // Act: the walk, then the oracle on the same rows put back to unstamped
      migrate(small, connection);
      Map<String, String> walked = snapshot(assets);
      execute(
          connection,
          "UPDATE assets SET asset_last_seen = NULL, asset_last_seen_source = NULL"
              + " WHERE asset_name = '"
              + SEED
              + "' AND asset_id <> '"
              + assets.get(4)
              + "'");
      execute(connection, SINGLE_UPDATE);
      Map<String, String> oracle = snapshot(assets);

      // Assert
      assertThat(walked).isEqualTo(oracle);
      assertThat(unstamped.values()).containsOnly("null/null", STAMPED + "/collector");
      assertThat(walked.values()).contains(STAMPED + "/collector").hasSizeGreaterThan(1);
      assertThat(walked.values().stream().filter(v -> v.endsWith("/agent")).count())
          .isGreaterThan(100);
      assertThat(pagesOf("assets")).as("the seed spans several ranges").isGreaterThan(1);
    }

    @Test
    @DisplayName("A table with no statistics yet is walked in batches of a default size")
    void given_noStatistics_should_useTheDefaultBatchSize() {
      // Act + Assert
      assertThat(pagesPerBatch(-1, 0, 10_000)).isEqualTo(UNKNOWN_DENSITY_PAGES_PER_BATCH);
      assertThat(pagesPerBatch(50_000, 1_000, 10_000)).isEqualTo(200);
    }
  }

  @Nested
  @DisplayName("WAL pacing")
  class Pacing {

    @Test
    @DisplayName(
        "The WAL pacer is awaited before the first range, after each committed range and after the"
            + " final pass")
    void given_walk_should_awaitThePacerBeforeTheFirstRangeAfterEachRangeAndTheFinalPass()
        throws Exception {
      // Arrange: compacted, so autovacuum cannot truncate pages before the walk counts them
      compact(connection, "assets");
      String asset = seedAsset();
      seedAgent(asset, LATEST);
      long ranges = pagesOf("assets");
      WalLagPacer pacer = mock(WalLagPacer.class);
      List<String> seenByTheWait = new ArrayList<>();
      doAnswer(
              call -> {
                seenByTheWait.add(lastSeen(asset));
                return null;
              })
          .when(pacer)
          .await();
      V6_20261121170000000__Add_asset_freshness paced =
          new V6_20261121170000000__Add_asset_freshness(1L, 0, "200ms", 50, ignored -> pacer);

      // Act
      migrate(paced, connection);

      // Assert: one wait before any write, one per range of one page, one after the final pass
      verify(pacer, times((int) ranges + 2)).await();
      assertThat(seenByTheWait).hasSize((int) ranges + 2).endsWith(LATEST + "/agent");
      assertThat(seenByTheWait.get(0)).isEqualTo("null/null");
    }

    @Test
    @DisplayName("Each range is committed: an interrupted run keeps what it wrote and resumes")
    void given_runInterrupted_should_keepTheCommittedRangesAndResume() throws Exception {
      // Arrange: the pacer fails right after the range that holds the asset
      String asset = seedAsset();
      seedAgent(asset, LATEST);
      long page =
          Long.parseLong(
              snapshotOf(
                  connection,
                  "SELECT (ctid::text::point)[0]::bigint FROM assets WHERE asset_id = '"
                      + asset
                      + "'"));
      WalLagPacer pacer = mock(WalLagPacer.class);
      AtomicInteger waits = new AtomicInteger();
      doAnswer(
              call -> {
                // wait 1 precedes the first range; the wait after range N is number N + 2
                if (waits.incrementAndGet() == page + 2) {
                  throw new IllegalStateException("interrupted");
                }
                return null;
              })
          .when(pacer)
          .await();
      V6_20261121170000000__Add_asset_freshness interrupted =
          new V6_20261121170000000__Add_asset_freshness(1L, 0, "200ms", 50, ignored -> pacer);

      // Act
      assertThatThrownBy(() -> migrate(interrupted, connection))
          .isInstanceOf(IllegalStateException.class);

      // Assert: another session sees the range and the lock timeout was reset on the way out
      try (Connection other = dataSource.getConnection()) {
        assertThat(snapshotOf(other, "SHOW lock_timeout")).isEqualTo("0");
        assertThat(
                snapshotOf(
                    other,
                    "SELECT asset_last_seen_source FROM assets WHERE asset_id = '" + asset + "'"))
            .isEqualTo("agent");
      }
      migrate(small, connection);
      assertThat(lastSeen(asset)).isEqualTo(LATEST + "/agent");
    }
  }

  @Nested
  @DisplayName("Schema")
  class Schema {

    @Test
    @DisplayName("The index is built again when it is missing, and a rerun keeps it")
    void given_missingIndex_should_buildItOutsideATransaction() throws Exception {
      // Arrange
      execute(connection, "DROP INDEX IF EXISTS " + INDEX);

      // Act
      migrate(small, connection);
      migrate(small, connection);

      // Assert
      assertThat(isValid()).isTrue();
      assertThat(definition()).contains("(tenant_id, asset_last_seen)");
    }

    @Test
    @DisplayName("An index left invalid by an interrupted concurrent build is built again")
    void given_invalidIndex_should_buildItAgain() throws Exception {
      // Arrange: a concurrent build creates its index, then waits for the transactions that may
      // write to the table; one holds a write lock, so the build times out and leaves it invalid
      execute(connection, "DROP INDEX IF EXISTS " + INDEX);
      try (Connection writer = dataSource.getConnection()) {
        writer.setAutoCommit(false);
        try (Statement statement = writer.createStatement()) {
          statement.execute("LOCK TABLE assets IN ROW EXCLUSIVE MODE");
          execute(connection, "SET statement_timeout = '1s'");
          assertThatThrownBy(
                  () ->
                      execute(
                          connection,
                          "CREATE INDEX CONCURRENTLY " + INDEX + " ON assets (asset_last_seen)"))
              .isInstanceOf(SQLException.class);
          execute(connection, "RESET statement_timeout");
        } finally {
          writer.rollback();
        }
      }
      assertThat(isValid()).as("the interrupted build left an invalid index").isFalse();

      // Act
      migrate(small, connection);

      // Assert
      assertThat(isValid()).isTrue();
      assertThat(definition()).contains("(tenant_id, asset_last_seen)");
    }

    @Test
    @DisplayName("The columns are added once the lock another transaction holds is released")
    void given_lockedTable_should_retryTheColumnsUntilReleased() throws Exception {
      // Arrange: the columns are missing and a reader holds the table
      execute(connection, "ALTER TABLE assets DROP COLUMN IF EXISTS asset_last_seen CASCADE");
      execute(connection, "ALTER TABLE assets DROP COLUMN IF EXISTS asset_last_seen_source");
      CompletableFuture<Void> run;
      try (Connection reader = dataSource.getConnection()) {
        reader.setAutoCommit(false);
        try (Statement statement = reader.createStatement()) {
          statement.execute("LOCK TABLE assets IN ACCESS SHARE MODE");
          run =
              CompletableFuture.runAsync(
                  () -> {
                    try (Connection migrating = dataSource.getConnection()) {
                      migrate(small, migrating);
                    } catch (Exception e) {
                      throw new IllegalStateException(e);
                    }
                  });
          // Longer than the lock timeout: the migration has timed out and retried at least once
          TimeUnit.MILLISECONDS.sleep(600);
          assertThat(run).isNotDone();
        } finally {
          reader.rollback();
        }
      }

      // Act
      run.get(30, TimeUnit.SECONDS);

      // Assert
      assertThat(columnCount()).isEqualTo(2);
      assertThat(isValid()).isTrue();
    }

    @Test
    @DisplayName("The lock timeout set for the run does not outlive it")
    void given_run_should_resetTheLockTimeout() throws Exception {
      // Act
      migrate(small, connection);

      // Assert
      assertThat(snapshotOf(connection, "SHOW lock_timeout")).isEqualTo("0");
    }
  }

  // -- HELPERS --

  private String seedAsset() throws SQLException {
    String id = UUID.randomUUID().toString();
    execute(
        connection,
        "INSERT INTO assets (asset_id, asset_name, asset_type) VALUES ('"
            + id
            + "', '"
            + SEED
            + "', 'Endpoint')");
    seededAssets.add(id);
    return id;
  }

  private void seedAgent(String asset, Instant lastSeen) throws SQLException {
    try (var insert =
        connection.prepareStatement(
            "INSERT INTO agents (agent_id, agent_asset, agent_privilege, agent_deployment_mode,"
                + " agent_executed_by_user, agent_last_seen) VALUES (?, ?, 'admin', 'service',"
                + " 'root', ?)")) {
      insert.setString(1, UUID.randomUUID().toString());
      insert.setString(2, asset);
      insert.setTimestamp(3, lastSeen == null ? null : Timestamp.from(lastSeen));
      insert.executeUpdate();
    }
  }

  /** {@code <last seen as an instant>/<source>}, {@code null/null} when unstamped. */
  private String lastSeen(String asset) throws SQLException {
    return snapshot(List.of(asset)).get(asset);
  }

  private Map<String, String> snapshot(List<String> assets) throws SQLException {
    Map<String, String> state = new LinkedHashMap<>();
    try (var read =
        connection.prepareStatement(
            "SELECT asset_id, asset_last_seen, asset_last_seen_source FROM assets"
                + " WHERE asset_id = ANY (?) ORDER BY asset_id")) {
      read.setArray(1, connection.createArrayOf("varchar", assets.toArray()));
      try (ResultSet rows = read.executeQuery()) {
        while (rows.next()) {
          Timestamp seen = rows.getTimestamp(2);
          state.put(
              rows.getString(1),
              (seen == null ? null : seen.toInstant()) + "/" + rows.getString(3));
        }
      }
    }
    return state;
  }

  private long pagesOf(String table) throws SQLException {
    return Long.parseLong(
        snapshotOf(
            connection,
            "SELECT pg_relation_size('" + table + "') / current_setting('block_size')::bigint"));
  }

  private int columnCount() throws SQLException {
    return Integer.parseInt(
        snapshotOf(
            connection,
            "SELECT count(*) FROM information_schema.columns WHERE table_name = 'assets'"
                + " AND column_name IN ('asset_last_seen', 'asset_last_seen_source')"));
  }

  private boolean isValid() throws SQLException {
    return "true"
        .equals(
            snapshotOf(
                connection,
                "SELECT i.indisvalid::text FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid"
                    + " WHERE c.relname = '"
                    + INDEX
                    + "'"));
  }

  private String definition() throws SQLException {
    return snapshotOf(
        connection, "SELECT indexdef FROM pg_indexes WHERE indexname = '" + INDEX + "'");
  }

  private static String snapshotOf(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet row = statement.executeQuery(sql)) {
      return row.next() ? row.getString(1) : null;
    }
  }
}

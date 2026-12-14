package io.openaev.migration;

import static io.openaev.database.model.BaseInjectExpectation.UNTESTED_RESULT_PREFIX;
import static io.openaev.service.InjectExpectationUtils.FAILED_SCORE_VALUE;

import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService;
import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.BiFunction;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * An asset group expectation's score now comes from its assets only. Older builds let assessment
 * injectors answer the asset group row itself with a VULNERABLE verdict that names no asset, and
 * the recompute kept it over the assets. This removes those direct verdicts, then recomputes every
 * asset group row from its assets, which also repairs the rows recomputed with a partial clearance.
 *
 * <p>Both tables grow with use, so each step follows ADR-023: page ranges in physical order, one
 * commit per range, {@link WalLagPacer} before the first range and after each, a short {@code
 * lock_timeout} with retry. Each step only matches rows still to change, so a restart resumes.
 */
@Slf4j
@Component
public class V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets
    extends BaseJavaMigration {

  static final String RESULTS = "inject_expectation_results";
  static final String EXPECTATIONS = "injects_expectations";

  static final int TARGET_ROWS_PER_BATCH = 10_000;
  static final long UNKNOWN_DENSITY_PAGES_PER_BATCH = 100;
  static final String LOCK_TIMEOUT = "5s";
  static final int LOCK_RETRY_MILLIS = 5_000;
  private static final String LOCK_NOT_AVAILABLE = "55P03";

  private static final String ASSET_GROUP_ROW =
      "g.asset_group_id IS NOT NULL AND g.asset_id IS NULL AND g.agent_id IS NULL";

  /** Same filter as the direct verdicts {@code reconcileWithDirectVulnerableVerdict} kept. */
  static final String DELETE_DIRECT_VERDICTS =
      "WITH deleted AS (DELETE FROM "
          + RESULTS
          + " r USING "
          + EXPECTATIONS
          + " g WHERE r.ctid >= ?::tid AND r.ctid < ?::tid"
          + " AND r.inject_expectation_result_inject_expectation_id = g.inject_expectation_id"
          + " AND "
          + ASSET_GROUP_ROW
          + " AND g.inject_expectation_type = 'VULNERABILITY'"
          + " AND r.inject_expectation_result_source_id IS DISTINCT FROM '"
          + ExpectationsExpirationManagerConfig.COLLECTOR_ID
          + "' AND r.inject_expectation_result_result IS DISTINCT FROM '"
          + ExpectationsExpirationManagerService.EXPIRED
          + "' AND r.inject_expectation_result_score < g.inject_expectation_expected_score"
          + " RETURNING g.inject_expectation_id AS id)"
          + " UPDATE "
          + EXPECTATIONS
          + " SET inject_expectation_updated_at = now()"
          + " WHERE inject_expectation_id IN (SELECT id FROM deleted)";

  /**
   * {@code computeChildrenScore} over the tested assets of the group: at least one success
   * (validation on one asset) or all successes (on every asset), else a failure when the others
   * failed. A group whose assets are all untested is left as it is.
   */
  private static final String SCORE_FROM_ASSETS =
      "CASE WHEN g.inject_expectation_group"
          + " THEN CASE WHEN c.successes > 0 THEN g.inject_expectation_expected_score"
          + " WHEN c.failures = c.tested THEN "
          + FAILED_SCORE_VALUE
          + " END"
          + " ELSE CASE WHEN c.successes = c.tested THEN g.inject_expectation_expected_score"
          + " WHEN c.failures > 0 THEN "
          + FAILED_SCORE_VALUE
          + " END END";

  /** The tested assets of each group row of the range, counted by verdict. */
  private static final String GROUPS_WITH_TESTED_ASSETS =
      "SELECT g.inject_expectation_id AS id, "
          + SCORE_FROM_ASSETS
          + " AS score FROM "
          + EXPECTATIONS
          + " g CROSS JOIN LATERAL (SELECT count(*) AS tested,"
          + " count(*) FILTER (WHERE a.inject_expectation_score >= g.inject_expectation_expected_score)"
          + " AS successes,"
          + " count(*) FILTER (WHERE a.inject_expectation_score < g.inject_expectation_expected_score)"
          + " AS failures FROM "
          + EXPECTATIONS
          + " a WHERE a.inject_id = g.inject_id AND a.asset_group_id = g.asset_group_id"
          + " AND a.inject_expectation_type = g.inject_expectation_type"
          + " AND a.asset_id IS NOT NULL AND a.agent_id IS NULL"
          + " AND NOT (a.inject_expectation_score IS NULL AND EXISTS (SELECT 1 FROM "
          + RESULTS
          + " u WHERE u.inject_expectation_result_inject_expectation_id = a.inject_expectation_id"
          + " AND u.inject_expectation_result_result LIKE '"
          + UNTESTED_RESULT_PREFIX
          + "%'))) c"
          + " WHERE g.ctid >= ?::tid AND g.ctid < ?::tid AND "
          + ASSET_GROUP_ROW
          + " AND g.inject_expectation_expected_score IS NOT NULL AND c.tested > 0";

  static final String RECOMPUTE_GROUPS =
      "UPDATE "
          + EXPECTATIONS
          + " t SET inject_expectation_score = s.score, inject_expectation_updated_at = now()"
          + " FROM ("
          + GROUPS_WITH_TESTED_ASSETS
          + ") s WHERE t.inject_expectation_id = s.id"
          + " AND t.inject_expectation_score IS DISTINCT FROM s.score";

  private final Long pagesPerBatchOverride;
  private final BiFunction<Connection, String, WalLagPacer> pacerFactory;

  public V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets() {
    this(null, WalLagPacer::start);
  }

  V6_20261214120000000__Recompute_asset_group_expectations_from_their_assets(
      Long pagesPerBatchOverride, BiFunction<Connection, String, WalLagPacer> pacerFactory) {
    this.pagesPerBatchOverride = pagesPerBatchOverride;
    this.pacerFactory = pacerFactory;
  }

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    migrate(context.getConnection());
  }

  void migrate(Connection connection) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement statement = connection.createStatement()) {
      statement.execute("SET lock_timeout = '" + LOCK_TIMEOUT + "'");
    }
    try {
      walk(connection, RESULTS, DELETE_DIRECT_VERDICTS);
      walk(connection, EXPECTATIONS, RECOMPUTE_GROUPS);
    } finally {
      try (Statement statement = connection.createStatement()) {
        statement.execute("RESET lock_timeout");
      }
    }
  }

  private void walk(Connection connection, String table, String rangeSql) throws SQLException {
    WalLagPacer pacer = pacerFactory.apply(connection, table);
    pacer.await();
    TableSize size = tableSize(connection, table);
    long pagesPerBatch =
        pagesPerBatchOverride != null
            ? Math.max(1, pagesPerBatchOverride)
            : pagesPerBatch(size.estimatedRows(), size.estimatedPages());
    long written = 0;
    try (PreparedStatement update = connection.prepareStatement(rangeSql)) {
      for (long page = 0; page < size.pages(); page += pagesPerBatch) {
        update.setString(1, tid(page));
        update.setString(2, tid(page + pagesPerBatch));
        written += executeWithLockRetry(update, table);
        pacer.await();
      }
    }
    log.info("{}: {} row(s) written over {} page(s)", table, written, size.pages());
  }

  static long pagesPerBatch(long estimatedRows, long estimatedPages) {
    if (estimatedRows <= 0 || estimatedPages <= 0) {
      return UNKNOWN_DENSITY_PAGES_PER_BATCH;
    }
    double rowsPerPage = (double) estimatedRows / estimatedPages;
    return Math.max(1, Math.round(TARGET_ROWS_PER_BATCH / Math.max(rowsPerPage, 1.0)));
  }

  private static int executeWithLockRetry(PreparedStatement update, String table)
      throws SQLException {
    while (true) {
      try {
        return update.executeUpdate();
      } catch (SQLException e) {
        if (!LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
          throw e;
        }
        log.info("{}: waits for a row lock another transaction holds, retrying", table);
        sleep(LOCK_RETRY_MILLIS);
      }
    }
  }

  private static String tid(long page) {
    return "(" + page + ",0)";
  }

  private record TableSize(long pages, long estimatedRows, long estimatedPages) {}

  private static TableSize tableSize(Connection connection, String table) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT pg_relation_size(oid) / current_setting('block_size')::bigint,"
                    + " reltuples::bigint, relpages::bigint FROM pg_class WHERE oid = '"
                    + table
                    + "'::regclass")) {
      result.next();
      return new TableSize(result.getLong(1), result.getLong(2), result.getLong(3));
    }
  }

  private static void sleep(int millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("asset group expectation recompute interrupted", e);
    }
  }

  /* ROLLBACK
   No rollback: the deleted verdicts named no asset, and the recomputed scores are what the
   platform now writes.
  */
}

package io.openaev.migration;

import io.openaev.utils.migration.WalLagPacer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Makes every player of a team a member of the team's tenant, or removes them from the team and
 * from its simulation and scenario audiences.
 *
 * <p>A player is a member of the tenant of each team they play in. Two writers broke this rule:
 *
 * <ul>
 *   <li>imports created their users with no tenant at all and put them in the imported teams: a
 *       player who is a member of no tenant becomes a member of the tenant of each team they play
 *       in, as the import does now;
 *   <li>a user detached from a tenant stayed in its teams, so its injects still reached them. A
 *       player who is a member of other tenants only is removed from the team's tenant: nothing
 *       tells them apart from a user an import reused from another tenant, and an administrator of
 *       the tenant can add them back, which makes them a member.
 * </ul>
 *
 * <p>{@code exercises_teams_users} grows with every simulation run, so the cleanup follows ADR-023:
 * each link table is walked in ranges of pages in physical order, one commit per range, {@link
 * WalLagPacer} before the first range and after each, a short {@code lock_timeout} with retry, then
 * a final pass for the rows that moved while the walk ran. The memberships are committed first,
 * then both audiences are cleaned before the team memberships. Every statement is guarded by its
 * own predicate, so an interrupted run starts again from the memberships and finishes on the next
 * start. Only counts are logged. The team search documents do not hold the players, so no re-feed
 * is needed.
 */
@Slf4j
@Component
public class V6_20261211100000000__Remove_team_players_outside_team_tenant
    extends BaseJavaMigration {

  /** In cleanup order: the audiences before the team memberships they come from. */
  static final List<String> LINK_TABLES =
      List.of("exercises_teams_users", "scenarios_teams_users", "users_teams");

  static final int TARGET_ROWS_PER_BATCH = 10_000;
  static final long UNKNOWN_DENSITY_PAGES_PER_BATCH = 100;
  static final int PAUSE_MILLIS = 200;
  static final String LOCK_TIMEOUT = "5s";
  static final int LOCK_RETRY_MILLIS = 5_000;
  private static final String LOCK_NOT_AVAILABLE = "55P03";

  private static final String ATTACH_PLAYERS_OF_NO_TENANT =
      "INSERT INTO users_tenants (user_id, tenant_id)"
          + " SELECT DISTINCT ut_team.user_id, t.tenant_id FROM users_teams ut_team"
          + " JOIN teams t ON t.team_id = ut_team.team_id"
          + " WHERE NOT EXISTS (SELECT 1 FROM users_tenants ut WHERE ut.user_id = ut_team.user_id)"
          + " ON CONFLICT DO NOTHING";

  /** Deletes the links {@code %2$s} selects of {@code %1$s} whose player is outside the tenant. */
  private static final String REMOVE_OUTSIDERS =
      "DELETE FROM %1$s link USING teams t"
          + " WHERE %2$s AND t.team_id = link.team_id"
          + " AND NOT EXISTS (SELECT 1 FROM users_tenants ut"
          + " WHERE ut.user_id = link.user_id AND ut.tenant_id = t.tenant_id)";

  private static final String IN_RANGE = "link.ctid >= ?::tid AND link.ctid < ?::tid";

  private final Long pagesPerBatchOverride;
  private final int pauseMillis;
  private final String lockTimeout;
  private final int lockRetryMillis;

  public V6_20261211100000000__Remove_team_players_outside_team_tenant() {
    this(null, PAUSE_MILLIS, LOCK_TIMEOUT, LOCK_RETRY_MILLIS);
  }

  V6_20261211100000000__Remove_team_players_outside_team_tenant(
      Long pagesPerBatchOverride, int pauseMillis, String lockTimeout, int lockRetryMillis) {
    this.pagesPerBatchOverride = pagesPerBatchOverride;
    this.pauseMillis = pauseMillis;
    this.lockTimeout = lockTimeout;
    this.lockRetryMillis = lockRetryMillis;
  }

  /** {@link #UNKNOWN_DENSITY_PAGES_PER_BATCH} when the table has no statistics yet. */
  static long pagesPerBatch(long estimatedRows, long estimatedPages, int targetRowsPerBatch) {
    if (estimatedRows <= 0 || estimatedPages <= 0) {
      return UNKNOWN_DENSITY_PAGES_PER_BATCH;
    }
    double rowsPerPage = (double) estimatedRows / estimatedPages;
    long pages = Math.round(targetRowsPerBatch / Math.max(rowsPerPage, 1.0));
    return Math.max(1, pages);
  }

  @Override
  public boolean canExecuteInTransaction() {
    return false;
  }

  @Override
  public void migrate(Context context) throws Exception {
    migrate(context.getConnection());
  }

  /** Puts {@code connection} in autocommit mode: each range commits on its own. */
  void migrate(Connection connection) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement statement = connection.createStatement()) {
      // A constant of this class, never input.
      statement.execute("SET lock_timeout = '" + lockTimeout + "'");
    }
    try {
      WalLagPacer pacer = WalLagPacer.start(connection, "team players outside the team's tenant");
      // A restart lands here: no write until the WAL left by the last run is archived or replayed
      pacer.await();
      long attached;
      try (PreparedStatement attach = connection.prepareStatement(ATTACH_PLAYERS_OF_NO_TENANT)) {
        attached = withLockRetry("users_tenants", "attaching", attach::executeUpdate);
      }
      pacer.await();
      log.info("Made {} team player(s) of no tenant members of their team's tenant", attached);
      for (String table : LINK_TABLES) {
        long removed = walk(connection, table, pacer);
        try (PreparedStatement remove =
            connection.prepareStatement(REMOVE_OUTSIDERS.formatted(table, "true"))) {
          removed += withLockRetry(table, "the final pass", remove::executeUpdate);
        }
        pacer.await();
        log.info("{}: removed {} link(s) of players outside the team's tenant", table, removed);
      }
    } finally {
      try (Statement statement = connection.createStatement()) {
        statement.execute("RESET lock_timeout");
      }
    }
  }

  private long walk(Connection connection, String table, WalLagPacer pacer) throws SQLException {
    TableSize size = tableSize(connection, table);
    long pagesPerBatch =
        Math.max(
            1,
            pagesPerBatchOverride != null
                ? pagesPerBatchOverride
                : pagesPerBatch(
                    size.estimatedRows(), size.estimatedPages(), TARGET_ROWS_PER_BATCH));
    long removed = 0;
    try (PreparedStatement remove =
        connection.prepareStatement(REMOVE_OUTSIDERS.formatted(table, IN_RANGE))) {
      for (long page = 0; page < size.pages(); page += pagesPerBatch) {
        remove.setString(1, tid(page));
        remove.setString(2, tid(page + pagesPerBatch));
        removed += withLockRetry(table, "page " + page, remove::executeUpdate);
        sleep(pauseMillis);
        pacer.await();
      }
    }
    return removed;
  }

  @FunctionalInterface
  private interface SqlWork {
    long run() throws SQLException;
  }

  /**
   * Runs {@code work} again each time it times out on a lock another transaction holds: a waiting
   * lock request makes the next session on that table wait behind it.
   */
  private long withLockRetry(String table, String what, SqlWork work) throws SQLException {
    while (true) {
      try {
        return work.run();
      } catch (SQLException e) {
        if (!LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
          throw e;
        }
        log.info("{}: {} waits for a lock another transaction holds, retrying", table, what);
        sleep(lockRetryMillis);
      }
    }
  }

  private static String tid(long page) {
    return "(" + page + ",0)";
  }

  /**
   * {@code pages} is the size on disk and bounds the walk; the estimates only give the row density.
   */
  private record TableSize(long pages, long estimatedRows, long estimatedPages) {}

  private static TableSize tableSize(Connection connection, String table) throws SQLException {
    try (PreparedStatement query =
        connection.prepareStatement(
            "SELECT pg_relation_size(oid) / current_setting('block_size')::bigint,"
                + " reltuples::bigint, relpages::bigint FROM pg_class WHERE oid = ?::regclass")) {
      query.setString(1, table);
      try (ResultSet result = query.executeQuery()) {
        result.next();
        return new TableSize(result.getLong(1), result.getLong(2), result.getLong(3));
      }
    }
  }

  private void sleep(long millis) {
    if (millis <= 0) {
      return;
    }
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      // Stop here: the next start resumes from the links left in place.
      Thread.currentThread().interrupt();
      throw new IllegalStateException("team players cleanup interrupted", e);
    }
  }
}

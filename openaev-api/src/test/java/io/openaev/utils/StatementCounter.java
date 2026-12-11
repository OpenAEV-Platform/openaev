package io.openaev.utils;

import jakarta.persistence.EntityManager;
import java.util.function.Supplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

/**
 * Counts what a call reads from the database through the Hibernate statistics of the session
 * factory, keeping the fewest of {@link #RUNS} runs.
 *
 * <p>The statistics belong to the session factory shared by every test and count the statements of
 * every thread, the scheduled jobs of the test context included (the session cleanup goes through
 * JPA). Such a statement can land in one run, never in all of them, and other threads only ever add
 * to the count: the fewest run is the call's own cost. The statistics are put back as found.
 */
public final class StatementCounter {

  /** Runs of the call measured; the fewest is kept. */
  public static final int RUNS = 3;

  /**
   * What the cheapest run read: prepared statements, entity loads and executed queries (HQL, JPQL
   * and criteria), each the fewest.
   */
  public record Cost(long statements, long entityLoads, long queries) {}

  private StatementCounter() {}

  /** The fewest statements {@code call} prepares over {@link #RUNS} runs. */
  public static long fewestStatements(final EntityManager entityManager, final Supplier<?> call) {
    return cheapestRun(entityManager, () -> {}, call).statements();
  }

  /**
   * The fewest statements {@code call} prepares over {@link #RUNS} runs, {@code beforeEachRun}
   * running before each of them outside the count (to clear the persistence context, or to load
   * what the call reads).
   */
  public static long fewestStatements(
      final EntityManager entityManager, final Runnable beforeEachRun, final Supplier<?> call) {
    return cheapestRun(entityManager, beforeEachRun, call).statements();
  }

  /**
   * The fewest statements, entity loads and queries of {@link #RUNS} runs of {@code call}, {@code
   * beforeEachRun} running before each of them outside the count.
   */
  public static Cost cheapestRun(
      final EntityManager entityManager, final Runnable beforeEachRun, final Supplier<?> call) {
    Statistics stats =
        entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
    boolean statisticsWereEnabled = stats.isStatisticsEnabled();
    stats.setStatisticsEnabled(true);
    long statements = Long.MAX_VALUE;
    long entityLoads = Long.MAX_VALUE;
    long queries = Long.MAX_VALUE;
    try {
      for (int run = 0; run < RUNS; run++) {
        beforeEachRun.run();
        stats.clear();
        call.get();
        statements = Math.min(statements, stats.getPrepareStatementCount());
        entityLoads = Math.min(entityLoads, stats.getEntityLoadCount());
        queries = Math.min(queries, stats.getQueryExecutionCount());
      }
    } finally {
      stats.setStatisticsEnabled(statisticsWereEnabled);
    }
    return new Cost(statements, entityLoads, queries);
  }
}

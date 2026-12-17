package io.openaev.bench;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

/**
 * Not a test: measures the WAL each Flyway migration writes, one migration at a time, on a database
 * prepared outside the suite. Runs only when selected by name and when {@code bench.url} is set.
 *
 * <ul>
 *   <li>{@code bench.mode=prestate}: applies every migration but the ones named in {@code
 *       bench.added} (comma separated simple class names).
 *   <li>{@code bench.mode=run}: applies, one at a time and in version order, the migrations of
 *       {@code bench.added} that are not in {@code bench.skip}, between versions {@code bench.from}
 *       and {@code bench.to} (inclusive, optional); appends one line per migration to {@code
 *       bench.out}. {@code bench.slot=true} (default) creates a physical replication slot that
 *       never advances, so WAL accumulates the way it does behind a lagging archiver or replica.
 * </ul>
 */
class MigrationWalBench {

  @Test
  void run() throws Exception {
    String url = System.getProperty("bench.url");
    assumeTrue(url != null && !url.isBlank(), "bench.url not set");
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setUrl(url);
    dataSource.setUser("openaev");
    dataSource.setPassword("openaev");
    Path out = Path.of(System.getProperty("bench.out", "bench.txt"));
    Set<String> added = set("bench.added");
    Set<String> skip = set("bench.skip");
    switch (System.getProperty("bench.mode", "run")) {
      case "prestate" -> {
        long start = System.nanoTime();
        int applied =
            flyway(dataSource, migrations(name -> !added.contains(name)))
                .migrate()
                .migrationsExecuted;
        Files.writeString(
            out,
            "prestate.applied=" + applied + " seconds=" + (System.nanoTime() - start) / 1e9 + "\n");
      }
      case "run" -> measure(dataSource, out, added, skip);
      default -> throw new IllegalArgumentException("bench.mode");
    }
  }

  private static Set<String> set(String property) {
    String value = System.getProperty(property, "");
    return value.isBlank() ? Set.of() : Set.of(value.split(","));
  }

  private void measure(DataSource dataSource, Path out, Set<String> added, Set<String> skip)
      throws Exception {
    String from = System.getProperty("bench.from", "");
    String to = System.getProperty("bench.to", "");
    boolean slot = Boolean.parseBoolean(System.getProperty("bench.slot", "true"));
    List<JavaMigration> all = migrations(name -> !skip.contains(name));
    List<JavaMigration> steps =
        all.stream()
            .filter(m -> added.contains(simple(m)))
            .filter(m -> from.isBlank() || compare(m.getVersion().getVersion(), from) >= 0)
            .filter(m -> to.isBlank() || compare(m.getVersion().getVersion(), to) <= 0)
            .sorted(Comparator.comparing(m -> m.getVersion()))
            .toList();
    try (Connection admin = dataSource.getConnection();
        Statement statement = admin.createStatement()) {
      statement.execute("SET statement_timeout = 0");
      if (slot) {
        statement.execute(
            "SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots"
                + " WHERE slot_name = 'bench'");
        statement.execute("SELECT pg_create_physical_replication_slot('bench', true)");
      }
      try {
        for (JavaMigration step : steps) {
          String version = step.getVersion().getVersion();
          long[] before = counters(admin);
          Peak peak = new Peak(dataSource);
          peak.start();
          long start = System.nanoTime();
          String failure = "none";
          try {
            flyway(dataSource, all, version).migrate();
          } catch (Exception e) {
            failure = e.toString().replace('\n', ' ');
          }
          double seconds = (System.nanoTime() - start) / 1e9;
          peak.stop();
          long[] after = counters(admin);
          String line =
              String.format(
                  "%s | seconds=%.1f | lsn_bytes=%d | wal_bytes=%d | fpi=%d | records=%d | ckpt_timed=%d |"
                      + " ckpt_req=%d | peak_waldir_bytes=%d | peak_slot_lag_bytes=%d | failure=%s%n",
                  simple(step),
                  seconds,
                  after[0] - before[0],
                  after[5] - before[5],
                  after[1] - before[1],
                  after[2] - before[2],
                  after[3] - before[3],
                  after[4] - before[4],
                  peak.waldir.get(),
                  peak.lag.get(),
                  failure);
          Files.writeString(out, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
          if (!failure.equals("none")) {
            break;
          }
        }
      } finally {
        if (slot) {
          statement.execute(
              "SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots"
                  + " WHERE slot_name = 'bench'");
        }
      }
    }
  }

  /** wal bytes (as lsn offset), fpi, records, checkpoints timed, requested. */
  private static long[] counters(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet r =
            statement.executeQuery(
                "SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), '0/0')::bigint, w.wal_fpi,"
                    + " w.wal_records, c.num_timed, c.num_requested"
                    + ", w.wal_bytes::bigint FROM pg_stat_wal w, pg_stat_checkpointer c")) {
      r.next();
      return new long[] {
        r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6)
      };
    }
  }

  private static int compare(String a, String b) {
    return Arrays.compare(
        Arrays.stream(a.split("\\.")).mapToLong(Long::parseLong).toArray(),
        Arrays.stream(b.split("\\.")).mapToLong(Long::parseLong).toArray());
  }

  private static String simple(JavaMigration migration) {
    return migration.getClass().getSimpleName();
  }

  private static Flyway flyway(DataSource dataSource, List<JavaMigration> migrations) {
    return flyway(dataSource, migrations, "latest");
  }

  private static Flyway flyway(
      DataSource dataSource, List<JavaMigration> migrations, String target) {
    return Flyway.configure()
        .target(target)
        .dataSource(dataSource)
        .table("migrations")
        .locations("classpath:io/openaev/bench/no_location")
        .javaMigrations(migrations.toArray(JavaMigration[]::new))
        .baselineOnMigrate(true)
        .baselineVersion("0")
        .ignoreMigrationPatterns("*:missing", "*:future")
        .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
        .load();
  }

  private static List<JavaMigration> migrations(java.util.function.Predicate<String> keep)
      throws Exception {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AssignableTypeFilter(JavaMigration.class));
    List<JavaMigration> migrations = new ArrayList<>();
    for (BeanDefinition definition : scanner.findCandidateComponents("io.openaev.migration")) {
      String className = definition.getBeanClassName();
      String simpleName = className.substring(className.lastIndexOf('.') + 1);
      if (!simpleName.startsWith("V") || !keep.test(simpleName)) {
        continue;
      }
      migrations.add(
          (JavaMigration) Class.forName(className).getDeclaredConstructor().newInstance());
    }
    return migrations;
  }

  /** Peak size of pg_wal and of the lag of the bench slot, sampled every 500 ms. */
  private static final class Peak {
    final AtomicLong waldir = new AtomicLong();
    final AtomicLong lag = new AtomicLong();
    private final DataSource dataSource;
    private volatile boolean running = true;
    private Thread thread;

    Peak(DataSource dataSource) {
      this.dataSource = dataSource;
    }

    void start() {
      thread =
          new Thread(
              () -> {
                try (Connection c = dataSource.getConnection();
                    Statement s = c.createStatement()) {
                  while (running) {
                    try (ResultSet r =
                        s.executeQuery(
                            "SELECT (SELECT coalesce(sum(size), 0) FROM pg_ls_waldir())::bigint,"
                                + " coalesce((SELECT pg_wal_lsn_diff(pg_current_wal_lsn(),"
                                + " restart_lsn) FROM pg_replication_slots"
                                + " WHERE slot_name = 'bench'), 0)::bigint")) {
                      r.next();
                      waldir.accumulateAndGet(r.getLong(1), Math::max);
                      lag.accumulateAndGet(r.getLong(2), Math::max);
                    }
                    Thread.sleep(500);
                  }
                } catch (Exception e) {
                  // the run ended
                }
              });
      thread.setDaemon(true);
      thread.start();
    }

    void stop() throws InterruptedException {
      running = false;
      thread.join(2000);
    }
  }
}

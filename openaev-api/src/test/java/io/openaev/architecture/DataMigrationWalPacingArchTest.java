package io.openaev.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.architecture.DataMigrationWalPacingRules.Entry;
import io.openaev.architecture.DataMigrationWalPacingRules.TableSize;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Every Java migration that rewrites a growing table paces its WAL with {@code WalLagPacer}, or is
 * a line of {@code data-migration-wal-pacing-baseline.txt}. See {@link DataMigrationWalPacingRules}
 * for what the scan sees and misses; {@link DataMigrationWalPacingRulesTest} proves the rule fires
 * on fixtures.
 */
@DisplayName("Data migrations on a growing table pace their WAL")
class DataMigrationWalPacingArchTest {

  static final String BASELINE_RESOURCE = "data-migration-wal-pacing-baseline.txt";
  static final String SIZES_RESOURCE = "data-migration-table-sizes.txt";

  /**
   * The number of lines of the baseline. It is frozen with {@code hasSize}, not a ceiling: removing
   * a line forces this constant down in the same change, so no removed line stays as room for a new
   * one.
   */
  static final int BASELINE_SIZE = 93;

  /** Surefire runs with the module directory as working directory. */
  private static final Path MIGRATIONS = Path.of("src/main/java/io/openaev/migration");

  private static final int FEWEST_MIGRATIONS = 500;

  @Nested
  @DisplayName("Migrations of io.openaev.migration")
  class Migrations {

    @Test
    @DisplayName(
        "no migration rewrites a growing table without pacing its WAL, outside the baseline")
    void given_everyMigration_should_paceItsWalOnAGrowingTableOrBeListed() throws IOException {
      // Arrange
      Map<String, String> migrations = migrations();

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(migrations, sizes(), baseline());

      // Assert
      assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("the baseline holds exactly the frozen number of lines")
    void given_theBaseline_should_holdTheFrozenNumberOfLines() {
      // Act
      List<Entry> baseline = baseline();

      // Assert
      assertThat(baseline).hasSize(BASELINE_SIZE);
    }

    @Test
    @DisplayName("the scan reads the migrations and finds paced and unpaced growing rewrites")
    void given_theRealSources_should_notBeScannedVacuously() throws IOException {
      // Act
      Map<String, String> migrations = migrations();
      long unpacedGrowing =
          migrations.values().stream()
              .map(DataMigrationWalPacingRules::inspect)
              .filter(inspection -> !inspection.paced())
              .filter(
                  inspection ->
                      !DataMigrationWalPacingRules.growingRewrites(inspection, sizes()).isEmpty())
              .count();

      // Assert
      assertThat(migrations).hasSizeGreaterThanOrEqualTo(FEWEST_MIGRATIONS);
      assertThat(unpacedGrowing).isPositive();
      assertThat(sizes()).containsEntry("injects_statuses", TableSize.GROWING);
    }
  }

  static Map<String, String> migrations() throws IOException {
    Map<String, String> sources = new TreeMap<>();
    try (Stream<Path> files = Files.list(MIGRATIONS)) {
      for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
        String name = file.getFileName().toString();
        sources.put(name.substring(0, name.length() - ".java".length()), Files.readString(file));
      }
    }
    return sources;
  }

  static List<Entry> baseline() {
    List<Entry> entries = new ArrayList<>();
    List<String> lines = resourceLines(BASELINE_RESOURCE);
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i).strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      String[] parts = line.split("\\|", 3);
      entries.add(
          new Entry(
              i + 1,
              parts[0].strip(),
              parts.length > 1 ? parts[1].strip() : "",
              parts.length > 2 ? parts[2].strip() : ""));
    }
    return entries;
  }

  static Map<String, TableSize> sizes() {
    Map<String, TableSize> sizes = new TreeMap<>();
    for (String raw : resourceLines(SIZES_RESOURCE)) {
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      String[] parts = line.split("\\|", 3);
      assertThat(parts).as("table size line '%s'", line).hasSize(3);
      TableSize size = TableSize.valueOf(parts[1].strip().toUpperCase(java.util.Locale.ROOT));
      assertThat(sizes.put(parts[0].strip(), size)).as("duplicate table '%s'", parts[0]).isNull();
    }
    return sizes;
  }

  private static List<String> resourceLines(String resource) {
    try (InputStream in =
        DataMigrationWalPacingArchTest.class.getClassLoader().getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException(resource + " is missing from the classpath");
      }
      try (BufferedReader reader =
          new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
        return reader.lines().toList();
      }
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + resource, e);
    }
  }
}

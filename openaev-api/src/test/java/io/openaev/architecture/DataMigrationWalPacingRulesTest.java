package io.openaev.architecture;

import static io.openaev.architecture.DataMigrationWalPacingRules.BOUNDED;
import static io.openaev.architecture.DataMigrationWalPacingRules.RELEASED;
import static io.openaev.architecture.DataMigrationWalPacingRules.RELEASED_UP_TO;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.architecture.DataMigrationWalPacingRules.Entry;
import io.openaev.architecture.DataMigrationWalPacingRules.Inspection;
import io.openaev.architecture.DataMigrationWalPacingRules.Rewrite;
import io.openaev.architecture.DataMigrationWalPacingRules.TableSize;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("The WAL pacing rule on fixtures")
class DataMigrationWalPacingRulesTest {

  private static final String UNPACED = "V6_20261201100000000__Unpaced_update";
  private static final String PACED = "V6_20261201110000000__Paced_update";
  private static final String SMALL = "V6_20261201120000000__Small_update";
  private static final String LISTED = "V6_20261201130000000__Listed_update";

  private static final Map<String, TableSize> SIZES =
      Map.of(
          "injects_statuses", TableSize.GROWING,
          "findings", TableSize.GROWING,
          "tags", TableSize.BOUNDED);

  private static String migration(String body) {
    return "public class M {\n  void migrate() throws Exception {\n" + body + "\n  }\n}\n";
  }

  private static String update(String table) {
    return migration("    statement.execute(\"UPDATE " + table + " SET x = 1 WHERE y\");");
  }

  private static String paced(String body) {
    return migration(
        "    WalLagPacer pacer = WalLagPacer.start(connection, \"t\");\n"
            + body
            + "\n    pacer.await();");
  }

  private static Entry entry(String migration, String kind, String why) {
    return new Entry(1, migration, kind, why);
  }

  @Nested
  @DisplayName("Statements that rewrite data")
  class Statements {

    static Stream<Arguments> rewriting() {
      return Stream.of(
          Arguments.of("UPDATE injects_statuses SET a = 1", "UPDATE", "injects_statuses"),
          Arguments.of("UPDATE injects_statuses s SET a = 1", "UPDATE", "injects_statuses"),
          Arguments.of("DELETE FROM findings WHERE a", "DELETE", "findings"),
          Arguments.of(
              "INSERT INTO findings (a, b) SELECT a, b FROM x", "INSERT_SELECT", "findings"),
          Arguments.of("ALTER TABLE findings ALTER COLUMN a TYPE text", "ALTER_TYPE", "findings"),
          Arguments.of(
              "ALTER TABLE findings ADD COLUMN k uuid DEFAULT gen_random_uuid()",
              "ADD_COLUMN_REWRITE",
              "findings"),
          Arguments.of("VACUUM FULL findings", "VACUUM_FULL", "findings"),
          Arguments.of("CLUSTER findings USING idx", "CLUSTER", "findings"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rewriting")
    @DisplayName("each rewriting statement is found with its table")
    void given_aRewritingStatement_should_beFoundWithItsTable(
        String sql, String kind, String table) {
      // Arrange
      String source = migration("    statement.execute(\"" + sql + "\");");

      // Act
      Inspection inspection = DataMigrationWalPacingRules.inspect(source);

      // Assert
      assertThat(inspection.rewrites()).contains(new Rewrite(kind, table));
    }

    static Stream<String> harmless() {
      return Stream.of(
          "ALTER TABLE findings ADD COLUMN k text",
          "ALTER TABLE findings ADD COLUMN k timestamp DEFAULT now()",
          "INSERT INTO findings (a) VALUES (1)",
          "ALTER TABLE a ADD CONSTRAINT c FOREIGN KEY (b) REFERENCES findings ON DELETE SET NULL"
              + " ON UPDATE SET NULL",
          "CREATE INDEX CONCURRENTLY i ON findings (a)");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("harmless")
    @DisplayName("a statement that writes no rows is not a rewrite")
    void given_aStatementThatWritesNoRows_should_notBeARewrite(String sql) {
      // Arrange
      String source = migration("    statement.execute(\"" + sql + "\");");

      // Act
      Inspection inspection = DataMigrationWalPacingRules.inspect(source);

      // Assert
      assertThat(inspection.rewrites()).isEmpty();
    }

    @Test
    @DisplayName("literals joined by + and text blocks read as one statement")
    void given_aSplitStatement_should_beReadWhole() {
      // Arrange
      String source =
          migration(
              "    statement.execute(\"UPDATE findings\"\n        + \" SET a = 1\");\n"
                  + "    statement.execute(\"\"\"\n        DELETE FROM injects_statuses\n"
                  + "        WHERE a\n        \"\"\");");

      // Act
      Inspection inspection = DataMigrationWalPacingRules.inspect(source);

      // Assert
      assertThat(inspection.rewrites())
          .containsExactlyInAnyOrder(
              new Rewrite("UPDATE", "findings"), new Rewrite("DELETE", "injects_statuses"));
    }

    @Test
    @DisplayName("a statement in a comment is not read")
    void given_aStatementInAComment_should_notBeRead() {
      // Arrange
      String source =
          "/** UPDATE findings SET a = 1 */\n"
              + migration("    // DELETE FROM findings\n    statement.execute(\"SELECT 1\");");

      // Act
      Inspection inspection = DataMigrationWalPacingRules.inspect(source);

      // Assert
      assertThat(inspection.rewrites()).isEmpty();
    }

    @Test
    @DisplayName("a table named at runtime reads as an unknown table, which counts as growing")
    void given_aTableNamedAtRuntime_should_countAsGrowing() {
      // Arrange
      String source = migration("    statement.execute(\"UPDATE \" + table + \" SET a = 1\");");

      // Act
      Inspection inspection = DataMigrationWalPacingRules.inspect(source);

      // Assert
      assertThat(inspection.rewrites()).containsExactly(new Rewrite("UPDATE", "?"));
      assertThat(DataMigrationWalPacingRules.growingRewrites(inspection, SIZES)).hasSize(1);
    }
  }

  @Nested
  @DisplayName("Pacing")
  class Pacing {

    @Test
    @DisplayName("an unpaced update of a growing table is refused")
    void given_anUnpacedUpdateOfAGrowingTable_should_beRefused() {
      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(UNPACED, update("injects_statuses")), SIZES, List.of());

      // Assert
      assertThat(problems).hasSize(1);
      assertThat(problems.getFirst()).startsWith(UNPACED).contains("UPDATE injects_statuses");
    }

    @Test
    @DisplayName("a paced update of a growing table passes")
    void given_aPacedUpdateOfAGrowingTable_should_pass() {
      // Arrange
      String source = paced("    statement.execute(\"UPDATE injects_statuses SET x = 1\");");

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(Map.of(PACED, source), SIZES, List.of());

      // Assert
      assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("an update of a bounded table passes unpaced")
    void given_anUnpacedUpdateOfABoundedTable_should_pass() {
      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(Map.of(SMALL, update("tags")), SIZES, List.of());

      // Assert
      assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("the pacer named in a comment, or started and never awaited, does not pace")
    void given_aPacerThatIsNotUsed_should_notPace() {
      // Arrange
      String commented = "// WalLagPacer.start( then .await(\n" + update("injects_statuses");
      String neverAwaited =
          migration(
              "    WalLagPacer.start(connection, \"t\");\n"
                  + "    statement.execute(\"UPDATE injects_statuses SET x = 1\");");

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(UNPACED, commented, PACED, neverAwaited), SIZES, List.of());

      // Assert
      assertThat(problems).hasSize(2);
    }

    @Test
    @DisplayName("a table that is in neither size class is refused")
    void given_anUnclassifiedTable_should_beRefused() {
      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(SMALL, update("brand_new_table")), SIZES, List.of());

      // Assert
      assertThat(problems).singleElement().asString().contains("brand_new_table", "neither class");
    }
  }

  @Nested
  @DisplayName("Baseline")
  class Baseline {

    @Test
    @DisplayName("a listed unpaced migration passes")
    void given_aListedUnpacedMigration_should_pass() {
      // Arrange
      Entry listed = entry(LISTED, BOUNDED, "touches the ten rows of one tenant only");

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(LISTED, update("injects_statuses")), SIZES, List.of(listed));

      // Assert
      assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("a line for a migration that now paces its WAL is refused as stale")
    void given_aListedMigrationThatPaces_should_beStale() {
      // Arrange
      Entry listed = entry(PACED, BOUNDED, "touches the ten rows of one tenant only");
      String source = paced("    statement.execute(\"UPDATE injects_statuses SET x = 1\");");

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(Map.of(PACED, source), SIZES, List.of(listed));

      // Assert
      assertThat(problems).singleElement().asString().contains("paces its WAL now");
    }

    @Test
    @DisplayName("a line for a migration with no growing rewrite, or no migration, is stale")
    void given_aLineTheRuleDoesNotNeed_should_beStale() {
      // Arrange
      Entry small = entry(SMALL, BOUNDED, "touches the ten rows of one tenant only");
      Entry gone = entry("V6_20261201140000000__Gone", BOUNDED, "touches the ten rows of one");

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(SMALL, update("tags")), SIZES, List.of(small, gone));

      // Assert
      assertThat(problems).hasSize(2);
      assertThat(problems).anyMatch(problem -> problem.contains("rewrites no growing table"));
      assertThat(problems).anyMatch(problem -> problem.contains("no such migration"));
    }

    @Test
    @DisplayName("released covers a migration up to the cutoff and refuses a newer one")
    void given_aReleasedLine_should_stopAtTheCutoff() {
      // Arrange
      String older = "V3_72__Old_update";
      String newer = "V6_20261126110000000__Newer_update";
      Entry olderLine = entry(older, RELEASED, "shipped before the rule, found UPDATE");
      Entry newerLine = entry(newer, RELEASED, "shipped before the rule, found UPDATE");
      assertThat(DataMigrationWalPacingRules.compareVersions(older, RELEASED_UP_TO)).isNegative();

      // Act
      List<String> problems =
          DataMigrationWalPacingRules.violations(
              Map.of(older, update("findings"), newer, update("findings")),
              SIZES,
              List.of(olderLine, newerLine));

      // Assert
      assertThat(problems).singleElement().asString().startsWith("baseline line 1 '" + newer);
    }

    @Test
    @DisplayName("a malformed line is refused: duplicate, unknown kind, short reason")
    void given_aMalformedLine_should_beRefused() {
      // Arrange
      List<Entry> lines =
          List.of(
              entry(UNPACED, BOUNDED, "touches the ten rows of one tenant only"),
              entry(UNPACED, BOUNDED, "touches the ten rows of one tenant only"),
              entry(SMALL, "whatever", "touches the ten rows of one tenant only"),
              entry(LISTED, BOUNDED, "small"),
              entry("not a migration", BOUNDED, "touches the ten rows of one tenant only"));

      // Act
      List<String> problems = DataMigrationWalPacingRules.malformed(lines);

      // Assert
      assertThat(problems).hasSize(4);
    }
  }
}

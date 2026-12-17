package io.openaev.architecture;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rule behind {@link DataMigrationWalPacingArchTest}: a Java migration that rewrites rows of a
 * table that grows with use paces its WAL with {@code WalLagPacer}, or is listed, with a reason, in
 * {@code data-migration-wal-pacing-baseline.txt}.
 *
 * <p>A source scan, not an ArchUnit rule: the SQL of a migration is a string constant, which the
 * class files do not expose to ArchUnit. The scan reads the source, drops the comments, joins the
 * string literals a {@code +} chains together, and matches the statements that write many rows:
 * {@code UPDATE}, {@code DELETE FROM}, {@code INSERT ... SELECT}, a column type change, an added
 * column with a volatile or generated default, {@code VACUUM FULL}, {@code CLUSTER}. Code between
 * two literals (a variable, a call) becomes a marker, so a table named at runtime reads as an
 * unknown table and counts as growing.
 *
 * <p>What it does not see, so a green run is worth no more than this:
 *
 * <ul>
 *   <li>SQL outside a Java string literal: a {@code .sql} resource, a constant of another class, a
 *       statement a method returns;
 *   <li>a table the statement reaches through a view, a trigger or a cascade (a {@code DELETE} on a
 *       small parent that cascades to a large child);
 *   <li>a write through JPA or a repository: no migration does it today, and one would need its own
 *       rule;
 *   <li>how many rows a statement touches: a {@code WHERE} that selects ten rows of a growing table
 *       is flagged like a full rewrite, and the baseline is where such a migration says so;
 *   <li>whether the pacer is called in the loop that writes: the rule checks that {@code
 *       WalLagPacer.start(} and {@code .await(} both appear in the code of the migration;
 *   <li>statements that write WAL without rewriting rows: an index build, a constraint validation;
 *   <li>SQL text inside a log or error message, which reads as a statement.
 * </ul>
 */
final class DataMigrationWalPacingRules {

  /** How a table is sized. */
  enum TableSize {
    GROWING,
    BOUNDED
  }

  /** The kind of statement, and the table it rewrites ({@link #UNKNOWN_TABLE} when not named). */
  record Rewrite(String kind, String table) {}

  /** The shape of one inspected migration. */
  record Inspection(List<Rewrite> rewrites, boolean paced) {}

  static final String UNKNOWN_TABLE = "?";
  static final String PACER_START = "WalLagPacer.start(";
  static final String PACER_AWAIT = ".await(";

  private static final char DYNAMIC = '\u0001';
  private static final String ID = "\"?([a-z_][a-z0-9_]*)\"?";
  private static final String DYN = "(?:\\x01|%s|%\\d\\$s|\\{\\})";
  private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.DOTALL;

  private record Shape(String kind, Pattern pattern, boolean tableNamed) {}

  private static final List<Shape> SHAPES =
      List.of(
          shape(
              "UPDATE",
              "\\bUPDATE\\s+(?:ONLY\\s+)?" + ID + "(?:\\s+(?:AS\\s+)?[a-z_]\\w*)?\\s+SET\\b",
              true),
          shape("UPDATE", "\\bUPDATE\\s+(?:ONLY\\s+)?" + DYN, false),
          shape("DELETE", "\\bDELETE\\s+FROM\\s+(?:ONLY\\s+)?" + ID, true),
          shape("DELETE", "\\bDELETE\\s+FROM\\s+(?:ONLY\\s+)?" + DYN, false),
          shape(
              "INSERT_SELECT",
              "\\bINSERT\\s+INTO\\s+" + ID + "\\s*(?:\\([^)]*\\))?\\s*(?:SELECT|WITH)\\b",
              true),
          shape("INSERT_SELECT", "\\bINSERT\\s+INTO\\s+" + DYN + "[^;]*?\\bSELECT\\b", false),
          shape(
              "ALTER_TYPE",
              "\\bALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?(?:ONLY\\s+)?"
                  + ID
                  + "\\s+ALTER\\s+(?:COLUMN\\s+)?\"?\\w+\"?\\s+(?:SET\\s+DATA\\s+)?TYPE\\b",
              true),
          shape(
              "ADD_COLUMN_REWRITE",
              "\\bALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?(?:ONLY\\s+)?"
                  + ID
                  + "\\s+ADD\\s+(?:COLUMN\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?[^;]*?"
                  + "(?:DEFAULT\\s+(?:gen_random_uuid|random|clock_timestamp|uuid_generate_v\\d)"
                  + "\\s*\\(|GENERATED\\s+ALWAYS\\s+AS\\b[^;]*?\\bSTORED)",
              true),
          shape(
              "VACUUM_FULL",
              "\\bVACUUM\\s+(?:\\([^)]*FULL[^)]*\\)|FULL)\\s*(?:ANALYZE\\s*)?(?:" + ID + ")?",
              true),
          shape("CLUSTER", "\\bCLUSTER\\s+(?:VERBOSE\\s+)?" + ID + "\\s+USING\\b", true));

  /** Words the {@code UPDATE} shape reads as a table when it is the {@code ON UPDATE} action. */
  private static final Set<String> NOT_A_TABLE = Set.of("set", "no", "cascade", "restrict");

  private static final Pattern FILE_VERSION = Pattern.compile("^V(\\d+)_(\\d+)__");

  private DataMigrationWalPacingRules() {}

  private static Shape shape(String kind, String regex, boolean tableNamed) {
    return new Shape(kind, Pattern.compile(regex, FLAGS), tableNamed);
  }

  // ---------------------------------------------------------------------------------------------
  // Scan
  // ---------------------------------------------------------------------------------------------

  /** The source twice: the SQL text of its literals, and its code with the comments removed. */
  private record Lexed(String sql, String code) {}

  static Inspection inspect(String source) {
    Lexed lexed = lex(source);
    List<Rewrite> found = new ArrayList<>();
    Set<Rewrite> seen = new LinkedHashSet<>();
    for (Shape shape : SHAPES) {
      Matcher matcher = shape.pattern().matcher(lexed.sql());
      while (matcher.find()) {
        String table =
            shape.tableNamed() && matcher.groupCount() >= 1 && matcher.group(1) != null
                ? matcher.group(1).toLowerCase(Locale.ROOT)
                : UNKNOWN_TABLE;
        if (NOT_A_TABLE.contains(table)) {
          continue;
        }
        Rewrite rewrite = new Rewrite(shape.kind(), table);
        if (seen.add(rewrite)) {
          found.add(rewrite);
        }
      }
    }
    boolean paced = lexed.code().contains(PACER_START) && lexed.code().contains(PACER_AWAIT);
    return new Inspection(found, paced);
  }

  /**
   * One pass over the source. Comments are dropped from both views. In the SQL view, the content of
   * each string literal is kept, literals chained by a bare {@code +} are joined, and any other
   * code between two literals becomes {@link #DYNAMIC}.
   */
  private static Lexed lex(String source) {
    StringBuilder sql = new StringBuilder();
    StringBuilder code = new StringBuilder();
    StringBuilder gap = new StringBuilder();
    int i = 0;
    int n = source.length();
    while (i < n) {
      char c = source.charAt(i);
      if (source.startsWith("//", i)) {
        int end = source.indexOf('\n', i);
        i = end < 0 ? n : end;
      } else if (source.startsWith("/*", i)) {
        int end = source.indexOf("*/", i + 2);
        i = end < 0 ? n : end + 2;
        code.append(' ');
        gap.append(' ');
      } else if (source.startsWith("\"\"\"", i)) {
        int end = closingTextBlock(source, i + 3);
        flushGap(sql, gap);
        appendLiteral(sql, source.substring(i + 3, end));
        code.append(source, i, Math.min(n, end + 3));
        i = Math.min(n, end + 3);
      } else if (c == '"') {
        int end = closingQuote(source, i + 1, '"');
        flushGap(sql, gap);
        appendLiteral(sql, source.substring(i + 1, end));
        code.append(source, i, Math.min(n, end + 1));
        i = Math.min(n, end + 1);
      } else if (c == '\'') {
        int end = closingQuote(source, i + 1, '\'');
        code.append(source, i, Math.min(n, end + 1));
        gap.append("c");
        i = Math.min(n, end + 1);
      } else {
        code.append(c);
        gap.append(c);
        i++;
      }
    }
    return new Lexed(sql.toString(), code.toString());
  }

  /** Adds a separator when the code since the last literal is more than a {@code +} chain. */
  private static void flushGap(StringBuilder sql, StringBuilder gap) {
    if (!gap.toString().replace("+", "").isBlank()) {
      sql.append(DYNAMIC);
    }
    gap.setLength(0);
  }

  private static void appendLiteral(StringBuilder sql, String raw) {
    sql.append(
        raw.replace("\\n", " ").replace("\\t", " ").replace("\\\"", "\"").replace("\\\\", "\\"));
  }

  private static int closingQuote(String source, int from, char quote) {
    int i = from;
    while (i < source.length()) {
      char c = source.charAt(i);
      if (c == '\\') {
        i += 2;
      } else if (c == quote) {
        return i;
      } else {
        i++;
      }
    }
    return source.length();
  }

  private static int closingTextBlock(String source, int from) {
    int i = from;
    while (i < source.length()) {
      if (source.charAt(i) == '\\') {
        i += 2;
      } else if (source.startsWith("\"\"\"", i)) {
        return i;
      } else {
        i++;
      }
    }
    return source.length();
  }

  // ---------------------------------------------------------------------------------------------
  // Verdict
  // ---------------------------------------------------------------------------------------------

  /** One baseline line: {@code Migration_class_name | kind | reason}. */
  record Entry(int line, String migration, String kind, String why) {}

  static final String RELEASED = "released";
  static final String BOUNDED = "bounded";
  static final Set<String> KINDS = Set.of(RELEASED, BOUNDED);
  static final int MIN_WORDS = 4;

  /**
   * The newest migration shipped in a release before the rule existed. A {@code released} line may
   * name nothing newer: a later migration is paced, or says in a {@code bounded} line how few rows
   * it writes.
   */
  static final String RELEASED_UP_TO =
      "V6_20261126100000000__Fix_inject_status_sent_date_precision";

  /**
   * Everything wrong with the migrations, the table sizes and the baseline, one message each.
   *
   * @param migrations the source of each migration, by file name without {@code .java}
   * @param sizes the size class of each table a migration may rewrite
   * @param baseline the baseline lines
   */
  static List<String> violations(
      Map<String, String> migrations, Map<String, TableSize> sizes, List<Entry> baseline) {
    List<String> problems = new ArrayList<>(malformed(baseline));
    Map<String, Entry> listed = new TreeMap<>();
    for (Entry entry : baseline) {
      listed.putIfAbsent(entry.migration(), entry);
    }
    for (Entry entry : listed.values()) {
      problems.addAll(staleness(entry, migrations.get(entry.migration()), sizes));
    }
    for (Map.Entry<String, String> migration : new TreeMap<>(migrations).entrySet()) {
      String name = migration.getKey();
      Inspection inspection = inspect(migration.getValue());
      for (Rewrite rewrite : inspection.rewrites()) {
        if (!UNKNOWN_TABLE.equals(rewrite.table()) && !sizes.containsKey(rewrite.table())) {
          problems.add(
              name
                  + ": "
                  + rewrite.kind()
                  + " on '"
                  + rewrite.table()
                  + "' which is in neither class of data-migration-table-sizes.txt: add a line"
                  + " saying whether it grows with use");
        }
      }
      List<Rewrite> growing = growingRewrites(inspection, sizes);
      if (!growing.isEmpty() && !inspection.paced() && !listed.containsKey(name)) {
        problems.add(
            name
                + ": rewrites a growing table without pacing its WAL ("
                + describe(growing)
                + "): walk it in batches per ADR-023 and call WalLagPacer.start then await after"
                + " each committed batch, or list the migration in"
                + " data-migration-wal-pacing-baseline.txt with the bound on the rows it writes");
      }
    }
    return problems;
  }

  /** The rewrites of the migration that hit a growing table, or one the statement does not name. */
  static List<Rewrite> growingRewrites(Inspection inspection, Map<String, TableSize> sizes) {
    return inspection.rewrites().stream()
        .filter(
            rewrite ->
                UNKNOWN_TABLE.equals(rewrite.table())
                    || sizes.get(rewrite.table()) == TableSize.GROWING)
        .toList();
  }

  static String describe(List<Rewrite> rewrites) {
    return rewrites.stream()
        .map(rewrite -> rewrite.kind() + " " + rewrite.table())
        .reduce((a, b) -> a + ", " + b)
        .orElse("");
  }

  private static List<String> staleness(Entry entry, String source, Map<String, TableSize> sizes) {
    String where = "baseline line " + entry.line() + " '" + entry.migration() + "': ";
    if (source == null) {
      return List.of(where + "no such migration: remove the line");
    }
    Inspection inspection = inspect(source);
    if (inspection.paced()) {
      return List.of(where + "the migration paces its WAL now: remove the line");
    }
    if (growingRewrites(inspection, sizes).isEmpty()) {
      return List.of(
          where
              + "the migration rewrites no growing table (the rule does not need the line):"
              + " remove it");
    }
    if (RELEASED.equals(entry.kind()) && compareVersions(entry.migration(), RELEASED_UP_TO) > 0) {
      return List.of(
          where
              + "'released' is for a migration shipped before the rule, up to "
              + RELEASED_UP_TO
              + ": pace this one, or use 'bounded' with the bound on the rows it writes");
    }
    return List.of();
  }

  static List<String> malformed(List<Entry> baseline) {
    List<String> problems = new ArrayList<>();
    Map<String, Integer> first = new TreeMap<>();
    for (Entry entry : baseline) {
      String where = "baseline line " + entry.line() + " '" + entry.migration() + "': ";
      if (!FILE_VERSION.matcher(entry.migration()).find()) {
        problems.add(where + "the first column must be a migration class name, V<major>_<n>__Name");
      } else if (first.putIfAbsent(entry.migration(), entry.line()) != null) {
        problems.add(where + "duplicates line " + first.get(entry.migration()));
      } else if (!KINDS.contains(entry.kind())) {
        problems.add(
            where + "the second column must be one of " + KINDS.stream().sorted().toList());
      } else if (entry.why().isBlank() || entry.why().split("\\s+").length < MIN_WORDS) {
        problems.add(where + "needs a reason of at least " + MIN_WORDS + " words");
      }
    }
    return problems;
  }

  /** Orders two migration file names by Flyway version: major, then the number after it. */
  static int compareVersions(String a, String b) {
    return version(a).compareTo(version(b));
  }

  private static BigInteger version(String migration) {
    Matcher matcher = FILE_VERSION.matcher(migration);
    if (!matcher.find()) {
      throw new IllegalArgumentException("not a migration file name: " + migration);
    }
    return new BigInteger(matcher.group(1)).shiftLeft(80).add(new BigInteger(matcher.group(2)));
  }
}

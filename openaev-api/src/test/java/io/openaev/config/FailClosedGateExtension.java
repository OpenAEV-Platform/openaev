package io.openaev.config;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * WS1 fail-closed gate. Auto-registered for every test (JUnit extension autodetection), active only
 * under {@code -Dopenaev.failclosed.detector=on}, which every API shard of the pull request CI
 * passes (.github/actions/api-tests/action.yml); a local run without it pays nothing. It records
 * each test's fail-closed reads (via {@link FailClosedDetectorListener}, wired suite-wide by {@link
 * FailClosedDetectorContextCustomizerFactory}) and fails the test if a NEW one originates from
 * production code.
 *
 * <p>Waiving is a baseline diff, per-test so it is shard-safe. A read whose nearest caller is test
 * or fixture code is auto-waived (a test choosing not to scope is never a production bug). A read
 * from production code must be listed in {@code failclosed-baseline.txt} (by {@code class.method},
 * optionally limited to the tables it names, see {@link #isWaived}); anything else fails, i.e. a
 * genuinely new unscoped production path as tables are onboarded (WS2/WS3).
 */
public class FailClosedGateExtension implements BeforeEachCallback, AfterEachCallback {

  /** The flag that arms this gate; every API shard of the pull request CI sets it to {@code on}. */
  static final String DETECTOR_PROPERTY = "openaev.failclosed.detector";

  private static final boolean ENABLED = "on".equals(System.getProperty(DETECTOR_PROPERTY));
  private static final String UNKNOWN_CALLER = FailClosedDetectorListener.UNKNOWN_CALLER;
  private static final String BASELINE_RESOURCE = "/failclosed-baseline.txt";
  private static final Map<String, Set<String>> WAIVED =
      waivers(loadSignatureList(BASELINE_RESOURCE));

  /**
   * Separates the signature of a baseline line from the tables the line is limited to: {@code
   * io.openaev.Foo.bar tables=roles,groups}.
   */
  static final String TABLES_QUALIFIER = " tables=";

  /** Whether the gate is armed in this JVM. */
  static boolean isEnabled() {
    return ENABLED;
  }

  @Override
  public void beforeEach(ExtensionContext context) {
    if (ENABLED) {
      FailClosedAccessRecorder.start();
    }
  }

  @Override
  public void afterEach(ExtensionContext context) {
    if (!ENABLED) {
      return;
    }
    FailClosedAccessRecorder.stop();
    if (expectsEmptyScopeReads(context)) {
      return;
    }
    List<FailClosedAccessRecorder.Violation> violations = FailClosedAccessRecorder.violations();
    Set<String> waivedByTheTest = waivedReadsOf(context);
    List<String> offending = offendingSignatures(violations, waivedByTheTest);
    if (offending.isEmpty()) {
      return;
    }
    fail(
        "Fail-closed: production code read an active tenant table with no scope (would return zero "
            + "rows in production):\n  "
            + describeOffendingReads(violations, waivedByTheTest)
            + "\nScope the path (an HTTP TxCtx parameter, or the TenantScopedTransaction primitive "
            + "in background code). If it is intentional and safe, add the signature to "
            + "failclosed-baseline.txt with a reason.");
  }

  /**
   * Whether the test, or a class around it, carries {@link ExpectsEmptyScopeReads}. Extracted so
   * the lookup is unit-tested without the JUnit lifecycle.
   */
  static boolean expectsEmptyScopeReads(ExtensionContext context) {
    for (ExtensionContext current = context;
        current != null;
        current = current.getParent().orElse(null)) {
      if (current
          .getElement()
          .filter(e -> e.isAnnotationPresent(ExpectsEmptyScopeReads.class))
          .isPresent()) {
        return true;
      }
    }
    return false;
  }

  /**
   * The reads the test, or a class around it, waives for itself with {@link WaivesUnscopedReads}.
   *
   * @throws IllegalArgumentException when an entry names no table, since it would waive a whole
   *     site
   */
  static Set<String> waivedReadsOf(ExtensionContext context) {
    Set<String> reads = new HashSet<>();
    for (ExtensionContext current = context;
        current != null;
        current = current.getParent().orElse(null)) {
      current
          .getElement()
          .map(element -> element.getAnnotation(WaivesUnscopedReads.class))
          .ifPresent(annotation -> reads.addAll(Arrays.asList(annotation.reads())));
    }
    for (String read : reads) {
      int qualifier = read.indexOf(TABLES_QUALIFIER);
      if (qualifier < 0
          || read.substring(qualifier + TABLES_QUALIFIER.length()).replace(",", "").isBlank()) {
        throw new IllegalArgumentException(
            "@WaivesUnscopedReads entry '" + read + "' names no table: add" + TABLES_QUALIFIER);
      }
    }
    return reads;
  }

  /**
   * The distinct production call-site signatures that are not waived - the gate fails on a
   * non-empty result. Extracted so the decision is unit-tested directly, without the JUnit
   * lifecycle.
   */
  static List<String> offendingSignatures(
      Collection<FailClosedAccessRecorder.Violation> violations) {
    return offendingSignatures(violations, Set.of());
  }

  /**
   * The same, with the reads the running test waives for itself on top of the baseline, as {@link
   * #waivedReadsOf} returns them.
   */
  static List<String> offendingSignatures(
      Collection<FailClosedAccessRecorder.Violation> violations, Set<String> waivedByTheTest) {
    return offendingReads(violations, waivedByTheTest).stream()
        .map(v -> signature(v.caller()))
        .distinct()
        .toList();
  }

  /**
   * The offending signatures of the failure message, each followed by the threads that made its
   * reads, so a read from a scheduler, consumer or indexing thread shows as such.
   */
  static String describeOffendingReads(
      Collection<FailClosedAccessRecorder.Violation> violations, Set<String> waivedByTheTest) {
    Map<String, Set<String>> threads = new LinkedHashMap<>();
    for (FailClosedAccessRecorder.Violation read : offendingReads(violations, waivedByTheTest)) {
      threads.computeIfAbsent(signature(read.caller()), s -> new TreeSet<>()).add(read.thread());
    }
    return threads.entrySet().stream()
        .map(e -> e.getKey() + "\n    on thread " + String.join(", ", e.getValue()))
        .collect(Collectors.joining("\n  "));
  }

  private static List<FailClosedAccessRecorder.Violation> offendingReads(
      Collection<FailClosedAccessRecorder.Violation> violations, Set<String> waivedByTheTest) {
    Map<String, Set<String>> testWaivers = waivers(waivedByTheTest);
    return violations.stream()
        .filter(v -> !UNKNOWN_CALLER.equals(v.caller()))
        .filter(v -> !isTestCaller(v.caller()))
        .filter(v -> !isWaived(v, WAIVED))
        .filter(v -> !isWaived(v, testWaivers))
        .toList();
  }

  /**
   * Whether the baseline waives the read. A line with no tables waives every read at its site. A
   * line naming tables waives a read only when every active table the read names is listed, so a
   * read of another table at the same site stays offending. A read whose tables the detector could
   * not name is waived only by a line with no tables.
   */
  static boolean isWaived(
      FailClosedAccessRecorder.Violation violation, Map<String, Set<String>> waivers) {
    Set<String> tables = waivers.get(signature(violation.caller()));
    if (tables == null) {
      return false;
    }
    return tables.isEmpty()
        || tables.containsAll(Arrays.asList(violation.activeTables().split(",")));
  }

  /**
   * The baseline lines by signature, each with the tables it is limited to, empty for a line that
   * names none. A site listed both ways is waived for every table.
   */
  static Map<String, Set<String>> waivers(Set<String> lines) {
    Map<String, Set<String>> waivers = new HashMap<>();
    for (String line : lines) {
      int qualifier = line.indexOf(TABLES_QUALIFIER);
      String site = qualifier < 0 ? line : line.substring(0, qualifier).trim();
      Set<String> tables =
          qualifier < 0
              ? Set.of()
              : Arrays.stream(line.substring(qualifier + TABLES_QUALIFIER.length()).split(","))
                  .map(String::trim)
                  .filter(table -> !table.isEmpty())
                  .collect(Collectors.toSet());
      waivers.merge(
          site,
          tables,
          (known, added) -> {
            if (known.isEmpty() || added.isEmpty()) {
              return Set.of();
            }
            Set<String> union = new HashSet<>(known);
            union.addAll(added);
            return union;
          });
    }
    return waivers;
  }

  /**
   * The call site without its line number: {@code io.openaev.Foo.bar:42} -> {@code
   * io.openaev.Foo.bar}.
   */
  private static String signature(String caller) {
    int colon = caller.lastIndexOf(':');
    return colon < 0 ? caller : caller.substring(0, colon);
  }

  /**
   * True when the emitting frame is test or fixture code, which is never a production fail-closed
   * bug. Shares its rule with {@code WriteAttrStack.isTestFrame}, including why {@code .mockUser.}
   * and {@code *TestHelper} are markers rather than a bare {@code io.openaev.utils.} prefix (that
   * package also holds production utility classes under the same package name); see that method's
   * javadoc.
   */
  private static boolean isTestCaller(String caller) {
    String sig = signature(caller);
    int lastDot = sig.lastIndexOf('.');
    if (lastDot < 0) {
      return false;
    }
    String classFqn = sig.substring(0, lastDot);
    if (classFqn.contains(".fixtures.")
        || classFqn.contains(".utilstest.")
        || classFqn.contains(".composers.")
        || classFqn.contains(".mockUser.")) {
      return true;
    }
    String outer = classFqn.contains("$") ? classFqn.substring(0, classFqn.indexOf('$')) : classFqn;
    String simpleName = outer.substring(outer.lastIndexOf('.') + 1);
    return simpleName.endsWith("Test")
        || simpleName.endsWith("IT")
        || simpleName.endsWith("Benchmark")
        || simpleName.endsWith("TestHelper");
  }

  /**
   * One signature per line, {@code #} comments and blank lines ignored. A missing resource yields
   * an empty set.
   */
  private static Set<String> loadSignatureList(String resource) {
    Set<String> waived = new HashSet<>();
    try (InputStream in = FailClosedGateExtension.class.getResourceAsStream(resource)) {
      if (in == null) {
        return waived;
      }
      try (BufferedReader reader =
          new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          String trimmed = line.trim();
          if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
            waived.add(trimmed);
          }
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException("cannot read " + resource, e);
    }
    return waived;
  }
}

package io.openaev.architecture;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.javacrumbs.jsonunit.core.Option;

/**
 * Reference files under {@code src/test/resources/json-contract}; {@code
 * -Dopenaev.json-contract.record=true} writes those that differ from the current code and fails.
 */
public final class JsonReferenceFiles {

  static final String ROOT = "json-contract";
  private static final String RECORD_PROPERTY = "openaev.json-contract.record";

  private static final Pattern UUID =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  private static final Pattern ISO_INSTANT =
      Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2})");
  private static final Pattern TENANT_KEY = Pattern.compile("\"tenant(_id)?\"\\s*:");

  private JsonReferenceFiles() {}

  /** The reference text, without its trailing new line. */
  public static String read(String path) {
    String resource = "/" + ROOT + "/" + path;
    try (InputStream stream = JsonReferenceFiles.class.getResourceAsStream(resource)) {
      assertNotNull(stream, "missing reference file " + resource);
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Checks {@code actual} is the exact text of the reference file at {@code path}. */
  public static void assertSameText(String path, String actual) {
    check(path, actual, expected -> assertEquals(expected, actual, differs(path)));
  }

  /**
   * Checks {@code actual} holds the same JSON as the reference file at {@code path}: same keys,
   * same values with the same JSON types, same array order. The order of the keys of an object is
   * not compared: for a property read from a getter it follows the JVM's reflection order, which
   * changes between runs on the same code.
   */
  public static void assertSameJson(String path, String actual, Option... options) {
    check(
        path,
        actual,
        expected -> {
          var assertion = assertThatJson(actual).as(differs(path));
          if (options.length > 0) {
            assertion = assertion.when(options[0], Arrays.copyOfRange(options, 1, options.length));
          }
          assertion.isEqualTo(expected);
        });
  }

  /**
   * Checks JSON the platform sends out: it carries no {@code tenant} or {@code tenant_id} key, and
   * holds the same JSON as the reference once ids and instants are masked.
   */
  public static void assertSameOutboundJson(String path, String json) {
    assertFalse(
        exposesTenant(json),
        path + " carries a tenant field, which no JSON the platform sends out may carry");
    assertSameJson(path, indent(withoutVolatileValues(json)));
  }

  // When recording, a file that still matches is left alone, so the test goes on to its next
  // reference; a file that differs is written, then the test fails.
  private static void check(String path, String actual, Consumer<String> sameAs) {
    if (!Boolean.getBoolean(RECORD_PROPERTY)) {
      sameAs.accept(read(path));
      return;
    }
    assertNull(System.getenv("CI"), "references are never recorded on CI");
    Path file = recordRoot().resolve(path);
    try {
      if (Files.exists(file)) {
        try {
          sameAs.accept(Files.readString(file).stripTrailing());
          return;
        } catch (AssertionError differs) {
          // recorded below
        }
      }
      Files.createDirectories(file.getParent());
      Files.writeString(file, actual + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    fail("recorded " + file + "; rerun without -D" + RECORD_PROPERTY);
  }

  // The source folder of the references, found from the compiled test classes
  // (target/test-classes) rather than from the working directory.
  private static Path recordRoot() {
    try {
      Path testClasses =
          Path.of(
              JsonReferenceFiles.class.getProtectionDomain().getCodeSource().getLocation().toURI());
      Path root = testClasses.getParent().getParent().resolve("src/test/resources").resolve(ROOT);
      assertTrue(Files.isDirectory(root), "no reference folder at " + root);
      return root;
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String differs(String path) {
    return path
        + " differs from its reference: the JSON the platform writes changed. Fix the mapping;"
        + " record the reference again only for a change made on purpose.";
  }

  /**
   * Replaces the values that change from one run to the next (generated ids, current dates) with a
   * placeholder. A date keeps its shape, {@code <instant:frac:Z>}: whether it has a fraction of a
   * second, and its offset as written. The number of fraction digits follows the clock, so it is
   * not kept.
   */
  public static String withoutVolatileValues(String json) {
    String withoutIds = UUID.matcher(json).replaceAll("<uuid>");
    return ISO_INSTANT
        .matcher(withoutIds)
        .replaceAll(
            date ->
                "<instant:%s:%s>"
                    .formatted(date.group(1) == null ? "nofrac" : "frac", date.group(2)));
  }

  /** Whether the JSON carries a {@code tenant} or {@code tenant_id} key, at any depth. */
  public static boolean exposesTenant(String json) {
    return TENANT_KEY.matcher(json).find();
  }

  /**
   * Indents compact JSON, one value per line, keeping the text of every key and value and their
   * order. Readable reference files make a reviewed difference readable too.
   */
  public static String indent(String json) {
    StringBuilder out = new StringBuilder();
    int depth = 0;
    boolean inString = false;
    for (int i = 0; i < json.length(); i++) {
      char c = json.charAt(i);
      if (inString) {
        out.append(c);
        if (c == '\\') {
          out.append(json.charAt(++i));
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      switch (c) {
        case '"' -> {
          inString = true;
          out.append(c);
        }
        case '{', '[' -> {
          char close = c == '{' ? '}' : ']';
          int next = i + 1;
          while (next < json.length() && Character.isWhitespace(json.charAt(next))) {
            next++;
          }
          if (next < json.length() && json.charAt(next) == close) {
            out.append(c).append(close);
            i = next;
          } else {
            out.append(c).append('\n').append("  ".repeat(++depth));
          }
        }
        case '}', ']' -> out.append('\n').append("  ".repeat(--depth)).append(c);
        case ',' -> out.append(",\n").append("  ".repeat(depth));
        case ':' -> out.append(": ");
        default -> {
          if (!Character.isWhitespace(c)) {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }
}

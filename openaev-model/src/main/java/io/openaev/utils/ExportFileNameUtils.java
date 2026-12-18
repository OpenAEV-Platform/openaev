package io.openaev.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.http.ContentDisposition;

/**
 * Names of the entries and of the downloaded file of an export archive. Each entry name, and the
 * part of the downloaded file name taken from the object name, is a single file name: no path
 * separator, drive or stream colon, quote, control or format character, as written or once
 * normalised (NFKC).
 */
public final class ExportFileNameUtils {

  public static final String SCENARIO_ENTRY = "scenario.json";
  public static final String EXERCISE_ENTRY = "exercise.json";
  public static final String INJECTS_ENTRY = "injects.json";
  public static final String META_ENTRY = "meta.json";

  /**
   * The entries holding the JSON of a scenario, a simulation and injects. The exporter gives none
   * of these names to a document.
   */
  public static final Set<String> OBJECT_ENTRIES =
      Set.of(SCENARIO_ENTRY, EXERCISE_ENTRY, INJECTS_ENTRY);

  private static final String FALLBACK_BASE_NAME = "export";
  private static final String DOCUMENT_TARGET = "document_target";
  private static final int MAX_BASE_NAME_LENGTH = 150;
  private static final Set<String> FIXED_ENTRIES =
      Stream.concat(OBJECT_ENTRIES.stream(), Stream.of(META_ENTRY))
          .collect(Collectors.toUnmodifiableSet());
  private static final Pattern RESERVED_CHARACTER = Pattern.compile("[/\\\\:\"\\p{Cc}\\p{Cf}]");
  private static final Pattern PLAIN_EXTENSION = Pattern.compile("\\.([A-Za-z0-9]{1,16})$");
  // The stored name of an uploaded file: the MD5 of its content, a dot, then its extension.
  private static final Pattern CONTENT_ADDRESSED_PREFIX = Pattern.compile("^[0-9a-f]{32}\\.");

  private ExportFileNameUtils() {}

  /**
   * The entry name of a document: its stored target when that is one plain file name other than a
   * JSON entry of an export ({@code scenario.json}, {@code exercise.json}, {@code injects.json},
   * {@code meta.json}) or one of {@code otherEntries}, else the SHA-256 of the target followed by
   * its extension.
   */
  public static String getDocumentEntryName(String target, String... otherEntries) {
    Objects.requireNonNull(target, "document target");
    if (isPlainFileName(target) && !isEntryOfTheExport(target, otherEntries)) {
      return target;
    }
    return hashedEntryName(target);
  }

  /**
   * The entry names of the documents of one archive, by stored target, each name used once. A
   * target named by itself (see {@link #getDocumentEntryName(String, String...)}) is its own entry
   * name; another target takes its hashed name, hashed again while another target holds that name.
   */
  public static Map<String, String> buildDocumentEntryNames(Collection<String> targets) {
    Map<String, String> names = new HashMap<>();
    targets.stream()
        .filter(Objects::nonNull)
        .filter(target -> getDocumentEntryName(target).equals(target))
        .forEach(target -> names.put(target, target));
    Set<String> usedNames = new HashSet<>(names.values());
    targets.stream()
        .filter(Objects::nonNull)
        .distinct()
        .filter(target -> !names.containsKey(target))
        .forEach(
            target -> {
              String name = hashedEntryName(target);
              while (!usedNames.add(name)) {
                name = hashedEntryName(name);
              }
              names.put(target, name);
            });
    return names;
  }

  /** The SHA-256 of a name followed by the extension of that name. */
  private static String hashedEntryName(String name) {
    String hash = DigestUtils.sha256Hex(name);
    Matcher extension = PLAIN_EXTENSION.matcher(name);
    return extension.find() ? hash + "." + extension.group(1) : hash;
  }

  /**
   * Whether a name is one plain file name: no reserved character (see {@link #isReserved(int)}),
   * and no trailing dot or space, which also refuses {@code .} and {@code ..}, unless the name
   * starts with the MD5 prefix of an uploaded file (a file uploaded with no extension ends with a
   * dot). Letters and digits of every script are plain.
   */
  private static boolean isPlainFileName(String name) {
    return !name.isEmpty()
        && (CONTENT_ADDRESSED_PREFIX.matcher(name).find()
            || (!name.endsWith(".") && !name.endsWith(" ")))
        && name.codePoints().noneMatch(ExportFileNameUtils::isReserved);
  }

  /**
   * Whether a character is a path separator, a colon, a quote, or a control or format character
   * (bidirectional marks included), as written or once normalised (NFKC), so full-width forms count
   * too.
   */
  private static boolean isReserved(int codePoint) {
    String character = Character.toString(codePoint);
    return RESERVED_CHARACTER.matcher(character).find()
        || RESERVED_CHARACTER.matcher(Normalizer.normalize(character, Normalizer.Form.NFKC)).find();
  }

  /** Whether a name is a JSON entry of an export, or one of {@code otherEntries}, in any case. */
  private static boolean isEntryOfTheExport(String name, String... otherEntries) {
    return FIXED_ENTRIES.contains(name.toLowerCase(Locale.ROOT))
        || Arrays.stream(otherEntries).anyMatch(name::equalsIgnoreCase);
  }

  /**
   * Sets the {@code document_target} of each document listed under {@code documentsField} of an
   * exported JSON to the entry name of its document in {@code entryNames}: the import finds the
   * entry of a document by that field. Other fields of the export, inject contents included, and a
   * target with no entry name are left as they are.
   */
  public static void rewriteDocumentTargets(
      JsonNode export, String documentsField, Map<String, String> entryNames) {
    for (JsonNode document : export.path(documentsField)) {
      JsonNode target = document.get(DOCUMENT_TARGET);
      if (target != null && target.isTextual() && entryNames.containsKey(target.textValue())) {
        ((ObjectNode) document).put(DOCUMENT_TARGET, entryNames.get(target.textValue()));
      }
    }
  }

  /**
   * The start of a downloaded file name taken from an object name: its first 150 code points, where
   * each reserved character (see {@link #isReserved(int)}) becomes an underscore, and a name left
   * with no letter or digit becomes {@code export}.
   */
  private static String buildDownloadBaseName(String objectName) {
    String name =
        (objectName == null ? "" : objectName)
            .codePoints()
            .limit(MAX_BASE_NAME_LENGTH)
            .map(codePoint -> isReserved(codePoint) ? '_' : codePoint)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
    return name.codePoints().anyMatch(Character::isLetterOrDigit) ? name : FALLBACK_BASE_NAME;
  }

  /**
   * The downloaded file name of an archive: the object name as a download base name, the current
   * instant in ISO-8601 (with its colons) and the export options, joined by underscores, then
   * {@code .zip}.
   */
  public static String buildZipFileName(String objectName, String options) {
    return buildDownloadBaseName(objectName) + "_" + Instant.now() + "_" + options + ".zip";
  }

  /** The {@code Content-Disposition} value of a downloaded file, with its name in UTF-8. */
  public static String buildAttachmentHeader(String fileName) {
    return ContentDisposition.attachment()
        .filename(fileName, StandardCharsets.UTF_8)
        .build()
        .toString();
  }
}

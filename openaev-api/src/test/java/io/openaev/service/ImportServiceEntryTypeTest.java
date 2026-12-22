package io.openaev.service;

import static io.openaev.utils.ExportFileNameUtils.SCENARIO_ENTRY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.service.ImportService.EntryKind;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.util.unit.DataSize;

@DisplayName("ImportService kind of an archive entry, told from the entry itself")
class ImportServiceEntryTypeTest {

  private static final int MAX_ENTRY_BYTES = 1024;

  private final ObjectMapper mapper = new ObjectMapper();
  private final ImportArchiveReader archiveReader =
      new ImportArchiveReader(
          DataSize.ofBytes(MAX_ENTRY_BYTES), DataSize.ofBytes(4L * MAX_ENTRY_BYTES), 16);

  private static byte[] bytes(String content) {
    return content.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] zipWith(String entryName) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry(entryName));
      zip.write(bytes("{}"));
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  @Test
  @DisplayName("An export JSON is the exported object")
  void exportJsonIsTheExport() {
    EntryKind kind =
        ImportService.inferEntryKind(
            "My scenario.json",
            bytes("{\"export_version\": 1, \"scenario_name\": \"x\"}"),
            mapper,
            archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.EXPORT);
  }

  @Test
  @DisplayName("The JSON extension is matched whatever its case")
  void jsonExtensionIsCaseInsensitive() {
    EntryKind kind =
        ImportService.inferEntryKind(
            "injects.JSON", bytes("{\"export_version\": 1}"), mapper, archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.EXPORT);
  }

  @Test
  @DisplayName("A JSON document without export_version stays an attachment")
  void jsonWithoutExportVersionIsAnAttachment() {
    EntryKind kind =
        ImportService.inferEntryKind(
            "documents/config.json",
            bytes("{\"key\": \"value\"}"),
            mapper,
            archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.ATTACHMENT);
  }

  @Test
  @DisplayName("A JSON array or invalid JSON stays an attachment")
  void jsonArrayOrInvalidJsonIsAnAttachment() {
    assertThat(
            ImportService.inferEntryKind(
                "list.json", bytes("[1, 2]"), mapper, archiveReader.newBudget()))
        .isEqualTo(EntryKind.ATTACHMENT);
    assertThat(
            ImportService.inferEntryKind(
                "broken.json", bytes("{not json"), mapper, archiveReader.newBudget()))
        .isEqualTo(EntryKind.ATTACHMENT);
  }

  @Test
  @DisplayName("A non-JSON file is an attachment")
  void nonJsonIsAnAttachment() {
    EntryKind kind =
        ImportService.inferEntryKind(
            "documents/report.pdf", bytes("%PDF-1.7"), mapper, archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.ATTACHMENT);
  }

  @Test
  @DisplayName("macOS archive metadata is never read as the exported object")
  void macOsMetadataIsAnAttachment() {
    EntryKind kind =
        ImportService.inferEntryKind(
            "__MACOSX/._My scenario.json",
            bytes("{\"export_version\": 1}"),
            mapper,
            archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.ATTACHMENT);
  }

  @Test
  @DisplayName("A nested zip holding a payload.json is a payload archive")
  void nestedPayloadZipIsAPayloadArchive() throws IOException {
    EntryKind kind =
        ImportService.inferEntryKind(
            "My payload.zip", zipWith("payload.json"), mapper, archiveReader.newBudget());

    assertThat(kind).isEqualTo(EntryKind.PAYLOAD_ARCHIVE);
  }

  @Test
  @DisplayName("A zip without payload.json, or an unreadable zip, stays an attachment")
  void otherZipIsAnAttachment() throws IOException {
    assertThat(
            ImportService.inferEntryKind(
                "documents/logs.zip", zipWith("log.txt"), mapper, archiveReader.newBudget()))
        .isEqualTo(EntryKind.ATTACHMENT);
    assertThat(
            ImportService.inferEntryKind(
                "documents/broken.zip", bytes("not a zip"), mapper, archiveReader.newBudget()))
        .isEqualTo(EntryKind.ATTACHMENT);
  }

  @Test
  @DisplayName("The documents an export references are listed by their document_target")
  void documentTargetsAreReadFromTheExport(@TempDir Path dir) throws IOException {
    String export =
        "{\"export_version\": 1, \"scenario_documents\": ["
            + "{\"document_target\": \"a1b2.json\"},"
            + " {\"document_target\": \"c3d4.zip\"}]}";
    Path archive = dir.resolve("export.zip");
    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      putEntry(zip, "My scenario.json", export);
      putEntry(zip, "a1b2.json", "{\"export_version\": 1}");
      putEntry(zip, "notes.json", "{\"document_target\": \"ignored.pdf\"}");
    }

    try (ZipFile zip = new ZipFile(archive.toFile())) {
      assertThat(ImportService.documentTargets(zip, mapper, archiveReader.newBudget()))
          .contains("a1b2.json", "c3d4.zip")
          .doesNotContain("ignored.pdf");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("documentFields")
  @DisplayName("Only the document fields of an export name the entries of its documents")
  void given_documentField_should_listTheTargetsOfThatFieldOnly(
      String field, String documents, @TempDir Path dir) throws IOException {
    // Arrange
    String export =
        "{\"export_version\": 1, \"%s\": %s, \"exercise_injects\": [{\"inject_content\":"
                .formatted(field, documents)
            + " {\"document_target\": \"content.json\"}}]}";
    Path archive = dir.resolve("export.zip");
    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      putEntry(zip, "Plan.json", export);
    }

    // Act
    Set<String> targets;
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      targets = ImportService.documentTargets(zip, mapper, archiveReader.newBudget());
    }

    // Assert
    assertThat(targets).containsExactly("listed.json");
  }

  static Stream<Arguments> documentFields() {
    String list = "[{\"document_target\": \"listed.json\"}]";
    return Stream.of(
        Arguments.of("exercise_documents", list),
        Arguments.of("scenario_documents", list),
        Arguments.of("inject_documents", list),
        Arguments.of("payload_arguments_documents", list),
        Arguments.of("payload_document", "{\"document_target\": \"listed.json\"}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("exportsListingEachOther")
  @DisplayName("An export listed as a document names the entries of its own documents only")
  void given_attachedExportListingTheExport_should_listTheDocumentsOfTheExportOnly(
      String exportEntry, Set<String> expectedTargets, @TempDir Path dir) throws IOException {
    // Arrange
    Path archive = dir.resolve("export.zip");
    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      putEntry(
          zip,
          exportEntry,
          "{\"export_version\": 1, \"scenario_documents\": [{\"document_target\": \"nested.json\"}]}");
      putEntry(
          zip,
          "nested.json",
          "{\"export_version\": 1, \"scenario_documents\": [{\"document_target\": \"%s\"}]}"
              .formatted(exportEntry));
    }

    // Act
    Set<String> targets;
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      targets = ImportService.documentTargets(zip, mapper, archiveReader.newBudget());
    }

    // Assert
    assertThat(targets).containsExactlyInAnyOrderElementsOf(expectedTargets);
  }

  static Stream<Arguments> exportsListingEachOther() {
    return Stream.of(
        // The name the exporter gives its JSON: the other export is its attachment.
        Arguments.of(SCENARIO_ENTRY, Set.of("nested.json")),
        // Two exports under other names, each listed by the other: both are attachments.
        Arguments.of("Plan.json", Set.of("nested.json", "Plan.json")));
  }

  @Test
  @DisplayName("The first pass refuses a JSON entry past the entry limit")
  void given_jsonEntryPastTheEntryLimit_should_refuseTheDocumentTargetsRead(@TempDir Path dir)
      throws IOException {
    // Arrange
    Path archive = dir.resolve("export.zip");
    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      putEntry(zip, "My scenario.json", "{\"export_version\": 1}" + " ".repeat(MAX_ENTRY_BYTES));
    }

    // Act
    Throwable refused;
    try (ZipFile zip = new ZipFile(archive.toFile())) {
      refused =
          catchThrowable(
              () -> ImportService.documentTargets(zip, mapper, archiveReader.newBudget()));
    }

    // Assert
    assertThat(refused).isInstanceOf(ImportArchiveLimitException.class);
  }

  private static void putEntry(ZipOutputStream zip, String name, String content)
      throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(bytes(content));
    zip.closeEntry();
  }
}

package io.openaev.importer;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.importer.ScenarioArchiveTestSupport.contentName;
import static io.openaev.rest.custom_dashboard.CustomDashboardApi.CUSTOM_DASHBOARDS_URI;
import static io.openaev.rest.custom_dashboard.CustomDashboardApi.TENANT_CUSTOM_DASHBOARDS_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.service.ArchiveImportLimiter.MAX_CONCURRENT_IMPORTS_KEY;
import static io.openaev.service.ImportArchiveReader.ARCHIVE_OVERHEAD_BYTES;
import static io.openaev.service.ImportArchiveReader.HEADER_BYTES_PER_ENTRY;
import static io.openaev.service.ImportArchiveReader.MAX_ENTRIES_KEY;
import static io.openaev.service.ImportArchiveReader.MAX_ENTRY_SIZE_KEY;
import static io.openaev.service.ImportArchiveReader.MAX_TOTAL_SIZE_KEY;
import static io.openaev.service.ImportService.STAGED_ARCHIVE_PREFIX;
import static io.openaev.service.ImportService.ZIP_PASSWORD;
import static io.openaev.utils.constants.Constants.IMPORTED_OBJECT_NAME_SUFFIX;
import static java.util.concurrent.TimeUnit.SECONDS;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.google.common.util.concurrent.Uninterruptibles;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.Scenario;
import io.openaev.database.repository.CustomDashboardRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.exception.ImportCapacityReachedException;
import io.openaev.importer.ScenarioArchiveTestSupport.ArchiveDocument;
import io.openaev.jsonapi.GenericJsonApiIUtils;
import io.openaev.jsonapi.ImportTypes;
import io.openaev.jsonapi.ZipJsonApi;
import io.openaev.service.FileService;
import io.openaev.service.ImportArchiveReader;
import io.openaev.service.ImportService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.ZipUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** An archive past a limit is refused, and the same archive within the limit imports. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@TestPropertySource(
    properties = {
      MAX_ENTRY_SIZE_KEY + "=" + ImportArchiveLimitsApiTest.MAX_ENTRY + "B",
      MAX_TOTAL_SIZE_KEY + "=" + ImportArchiveLimitsApiTest.MAX_TOTAL + "B",
      MAX_ENTRIES_KEY + "=" + ImportArchiveLimitsApiTest.MAX_ENTRIES,
      MAX_CONCURRENT_IMPORTS_KEY + "=" + ImportArchiveLimitsApiTest.MAX_CONCURRENT_IMPORTS
    })
@DisplayName("an import reads an uploaded archive within the configured limits")
class ImportArchiveLimitsApiTest extends IntegrationTest {

  static final int MAX_ENTRY = 64 * 1024;
  static final int MAX_TOTAL = 4 * MAX_ENTRY;
  static final int MAX_ENTRIES = 16;
  static final int MAX_CONCURRENT_IMPORTS = 1;
  // The export and its attachment archive are two entries of the import.
  private static final int ENTRIES_LEFT = MAX_ENTRIES - 2;
  // The largest archive file the scenario import opens.
  static final int MAX_ARCHIVE =
      Math.toIntExact(MAX_TOTAL + MAX_ENTRIES * HEADER_BYTES_PER_ENTRY + ARCHIVE_OVERHEAD_BYTES);
  private static final String SCENARIO_EXPORT = "starterpack/scenarios/scenario-test.zip";
  private static final String DASHBOARD_EXPORT = "starterpack/dashboards/default_home_v1.zip";

  enum Route {
    SCENARIO(SCENARIO_URI, SCENARIO_EXPORT, "starterpack"),
    SCENARIO_IN_TENANT(TENANT_SCENARIO_URI, SCENARIO_EXPORT, "starterpack"),
    DASHBOARD(CUSTOM_DASHBOARDS_URI, DASHBOARD_EXPORT, "Test 1"),
    DASHBOARD_IN_TENANT(TENANT_CUSTOM_DASHBOARDS_URI, DASHBOARD_EXPORT, "Test 1");

    final String uri;
    final String export;
    final String exportedName;

    Route(String uri, String export, String exportedName) {
      this.uri = uri;
      this.export = export;
      this.exportedName = exportedName;
    }
  }

  /** The limit a shape reaches, and the entry that reaches it, or the entry it repeats. */
  enum Shape {
    ENTRY_SIZE_ATTACHMENT,
    TOTAL_SIZE,
    ENTRY_COUNT,
    ENTRY_COUNT_DIRECTORIES,
    ARCHIVE_FILE_SIZE,
    // Read by the dashboard import only.
    ENTRY_NAMES,
    ENTRY_SIZE_META,
    // Read by the scenario import only.
    ENTRY_SIZE_PAYLOAD_ENTRY,
    ENTRY_SIZE_NESTED_PAYLOAD,
    ENTRY_SIZE_ATTACHMENTS_ARCHIVE,
    ENTRY_SIZE_ENCRYPTED_ATTACHMENT,
    ENTRY_SIZE_NESTED_ATTACHMENTS_ARCHIVE,
    ENTRY_SIZE_NESTED_ARGUMENTS_ARCHIVE,
    ENTRY_SIZE_NESTED_ENCRYPTED_ARGUMENT,
    ENTRY_SIZE_SKIPPED_NESTED_ENTRY,
    ENTRY_SIZE_TYPED_ARCHIVE_ENTRY,
    ENTRY_COUNT_NESTED_AFTER_PAYLOAD,
    ENTRY_COUNT_NESTED_AHEAD_OF_PAYLOAD,
    ENTRY_COUNT_PROBED_ARCHIVE_PAYLOAD_FIRST,
    ENTRY_COUNT_PROBED_ARCHIVE_PAYLOAD_LAST,
    TOTAL_SIZE_PROBED_ARCHIVE_PAYLOAD_FIRST,
    TOTAL_SIZE_PROBED_ARCHIVE_PAYLOAD_LAST,
    ENTRY_COUNT_PROBED_ARCHIVES,
    TOTAL_SIZE_PROBED_ARCHIVES,
    REPEATED_ATTACHMENTS_ARCHIVE,
    REPEATED_NESTED_ATTACHMENTS_ARCHIVE,
    REPEATED_NESTED_ARGUMENTS_ARCHIVE
  }

  /** The part of the archive a root type read finds at a limit or past it. */
  enum RootRead {
    DOCUMENT,
    ENTRY_AHEAD_OF_DOCUMENT,
    ENTRY_NAMES_AHEAD_OF_DOCUMENT,
    ARCHIVE_FILE_SIZE
  }

  /** The upload entry points of the platform's JSON:API import that take a file. */
  enum UploadPath {
    ROOT_TYPE,
    IMPORT,
    IMPORT_OF_TYPES
  }

  /** How the import that held the slot ended. */
  enum Ending {
    COMMITTED,
    ROLLED_BACK_ON_ERROR
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private CustomDashboardRepository customDashboardRepository;
  @Autowired private ZipJsonApi<CustomDashboard> zipJsonApi;
  @Autowired private ImportService importService;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private FileService fileService;
  @Autowired private ScenarioArchiveTestSupport archives;
  @MockitoSpyBean private ImportArchiveReader archiveReader;
  @Autowired private PlatformTransactionManager transactionManager;

  private String tenantA;
  private String storedFile;

  @AfterEach
  void removeStoredFile() throws Exception {
    if (storedFile != null) {
      fileService.deleteFile(tenantA, storedFile);
      storedFile = null;
    }
  }

  @BeforeEach
  void seedOneTenantWithImportCapabilities() throws Exception {
    Set<Capability> capabilities =
        Set.of(Capability.MANAGE_ASSESSMENT, Capability.MANAGE_DASHBOARDS);
    tenantA = tenantHelper.createTenantWithCapabilities("import-limits-a", capabilities).getId();
  }

  private static Stream<Arguments> routesAndShapes() {
    Stream<Arguments> everyRoute =
        Stream.of(Route.values())
            .flatMap(
                route ->
                    Stream.of(
                            Shape.ENTRY_SIZE_ATTACHMENT,
                            Shape.TOTAL_SIZE,
                            Shape.ENTRY_COUNT,
                            Shape.ENTRY_COUNT_DIRECTORIES,
                            Shape.ARCHIVE_FILE_SIZE)
                        .map(shape -> Arguments.of(route, shape)));
    Stream<Arguments> dashboardOnly =
        Stream.of(Route.DASHBOARD, Route.DASHBOARD_IN_TENANT)
            .flatMap(
                route ->
                    Stream.of(Shape.ENTRY_NAMES, Shape.ENTRY_SIZE_META)
                        .map(shape -> Arguments.of(route, shape)));
    Stream<Arguments> scenarioOnly =
        Stream.of(Shape.values())
            .skip(Shape.ENTRY_SIZE_PAYLOAD_ENTRY.ordinal())
            .map(shape -> Arguments.of(Route.SCENARIO, shape));
    return Stream.of(everyRoute, dashboardOnly, scenarioOnly).flatMap(shapes -> shapes);
  }

  private static Stream<Arguments> routesAndEndings() {
    return Stream.of(Route.values())
        .flatMap(route -> Stream.of(Ending.values()).map(ending -> Arguments.of(route, ending)));
  }

  private static byte[] spaces(int count) {
    byte[] bytes = new byte[count];
    Arrays.fill(bytes, (byte) ' ');
    return bytes;
  }

  private static byte[] padded(byte[] content, int size) {
    byte[] bytes = Arrays.copyOf(content, size);
    Arrays.fill(bytes, content.length, size, (byte) ' ');
    return bytes;
  }

  private static byte[] zip(Map<String, byte[]> entries) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  /** An archive encrypted with the password the export writes its attachments with. */
  private static byte[] encrypted(Map<String, byte[]> entries) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (var zip =
        new net.lingala.zip4j.io.outputstream.ZipOutputStream(out, ZIP_PASSWORD.toCharArray())) {
      for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.ZIP_STANDARD);
        parameters.setFileNameInZip(entry.getKey());
        zip.putNextEntry(parameters);
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  /** The archive without the record that ends it: no reader of the whole file opens it. */
  private static byte[] withoutEndRecord(byte[] archive) {
    return Arrays.copyOf(archive, archive.length - ZipEntry.ENDHDR);
  }

  /** An archive of two stored files, itself past the entry limit or within it. */
  private static byte[] storedOfSize(boolean past) throws Exception {
    byte[] content = spaces(MAX_ENTRY / 2 + (past ? 64 : -512));
    CRC32 crc = new CRC32();
    crc.update(content);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      for (String name : List.of("first.bin", "second.bin")) {
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(content.length);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  private static Map<String, byte[]> exportEntries(String resource) throws Exception {
    return ZipUtils.extractAllFilesFromZip(new ClassPathResource(resource).getContentAsByteArray());
  }

  private static int sizeOf(Map<String, byte[]> entries) {
    return entries.values().stream().mapToInt(content -> content.length).sum();
  }

  /** The genuine export of the route changed into the shape, past its limit or within it. */
  private static byte[] archive(Route route, Shape shape, boolean past) throws Exception {
    Map<String, byte[]> entries = exportEntries(route.export);
    byte[] export = entries.values().iterator().next();
    int entrySize = MAX_ENTRY + (past ? 1 : 0);
    switch (shape) {
      case ENTRY_SIZE_ATTACHMENT -> entries.put("filler.bin", spaces(entrySize));
      case TOTAL_SIZE -> {
        int fillers = MAX_TOTAL / MAX_ENTRY;
        int last = MAX_TOTAL - sizeOf(entries) - (fillers - 1) * MAX_ENTRY + (past ? 1 : 0);
        for (int i = 1; i < fillers; i++) {
          entries.put("filler-" + i + ".bin", spaces(MAX_ENTRY));
        }
        entries.put("filler-0.bin", spaces(last));
      }
      case ENTRY_COUNT -> {
        while (entries.size() < MAX_ENTRIES + (past ? 1 : 0)) {
          entries.put("filler-" + entries.size() + ".bin", spaces(1));
        }
      }
      case ENTRY_COUNT_DIRECTORIES -> {
        while (entries.size() < MAX_ENTRIES + (past ? 1 : 0)) {
          entries.put("folder-" + entries.size() + "/", new byte[0]);
        }
      }
      case ENTRY_NAMES ->
          entries.putAll(
              entriesNamedUpTo(
                  Math.toIntExact(MAX_ENTRIES * HEADER_BYTES_PER_ENTRY)
                      - entries.keySet().stream().mapToInt(String::length).sum(),
                  past));
      case ENTRY_SIZE_META -> entries.put("meta.json", spaces(entrySize));
      case ENTRY_SIZE_PAYLOAD_ENTRY ->
          entries = Map.of("payload.json.txt", padded(export, entrySize));
      case ENTRY_SIZE_NESTED_PAYLOAD ->
          entries = Map.of("bundle.zip", zip(Map.of("payload.json", padded(export, entrySize))));
      case ENTRY_SIZE_ATTACHMENTS_ARCHIVE -> entries.put("attachments.zip", storedOfSize(past));
      case ENTRY_SIZE_ENCRYPTED_ATTACHMENT ->
          entries.put("attachments.zip", encrypted(Map.of("filler.bin", spaces(entrySize))));
      case ENTRY_SIZE_NESTED_ATTACHMENTS_ARCHIVE ->
          entries = nested("attachments.zip", storedOfSize(past), export);
      case ENTRY_SIZE_NESTED_ARGUMENTS_ARCHIVE ->
          entries = nested("arguments_attachments.zip", storedOfSize(past), export);
      case ENTRY_SIZE_NESTED_ENCRYPTED_ARGUMENT ->
          entries =
              nested(
                  "arguments_attachments.zip",
                  encrypted(Map.of("filler.bin", spaces(entrySize))),
                  export);
      case ENTRY_SIZE_SKIPPED_NESTED_ENTRY ->
          entries = nested("skipped.bin", spaces(entrySize), export);
      case ENTRY_SIZE_TYPED_ARCHIVE_ENTRY ->
          entries.put("documents.zip", zip(Map.of("skipped.bin", spaces(entrySize))));
      case ENTRY_COUNT_NESTED_AFTER_PAYLOAD -> entries = payloadArchiveAtCount(export, true, past);
      case ENTRY_COUNT_NESTED_AHEAD_OF_PAYLOAD ->
          entries = payloadArchiveAtCount(export, false, past);
      case ENTRY_COUNT_PROBED_ARCHIVE_PAYLOAD_FIRST ->
          entries = probedArchiveBesidePayloadArchive(export, true, false, past);
      case ENTRY_COUNT_PROBED_ARCHIVE_PAYLOAD_LAST ->
          entries = probedArchiveBesidePayloadArchive(export, false, false, past);
      case TOTAL_SIZE_PROBED_ARCHIVE_PAYLOAD_FIRST ->
          entries = probedArchiveBesidePayloadArchive(export, true, true, past);
      case TOTAL_SIZE_PROBED_ARCHIVE_PAYLOAD_LAST ->
          entries = probedArchiveBesidePayloadArchive(export, false, true, past);
      case ENTRY_COUNT_PROBED_ARCHIVES -> entries.putAll(probedArchives(entries, false, past));
      case TOTAL_SIZE_PROBED_ARCHIVES -> entries.putAll(probedArchives(entries, true, past));
      case REPEATED_ATTACHMENTS_ARCHIVE -> {
        return zipHoldingAttachments(entries, "attachments.zip", past);
      }
      case REPEATED_NESTED_ATTACHMENTS_ARCHIVE ->
          entries = payloadArchiveHoldingAttachments(export, "attachments.zip", past);
      case REPEATED_NESTED_ARGUMENTS_ARCHIVE ->
          entries = payloadArchiveHoldingAttachments(export, "arguments_attachments.zip", past);
      case ARCHIVE_FILE_SIZE -> {
        return sizedFile(
            zip(entries), MAX_ARCHIVE + (past ? 1 : 0), route.export.equals(SCENARIO_EXPORT));
      }
    }
    return zip(entries);
  }

  /** The entries and an attachment archive of this name, or two of them when {@code repeated}. */
  private static byte[] zipHoldingAttachments(
      Map<String, byte[]> entries, String name, boolean repeated) throws Exception {
    Map<String, byte[]> held = new LinkedHashMap<>(entries);
    held.put(name, encrypted(Map.of("first.bin", spaces(1))));
    if (!repeated) {
      return zip(held);
    }
    // The zip writer refuses a repeated name: the second one is renamed in the bytes.
    String placeholder = "#" + name.substring(1);
    held.put(placeholder, encrypted(Map.of("second.bin", spaces(1))));
    return new String(zip(held), StandardCharsets.ISO_8859_1)
        .replace(placeholder, name)
        .getBytes(StandardCharsets.ISO_8859_1);
  }

  /** A payload archive holding the attachments, beside an attachment archive of the same name. */
  private static Map<String, byte[]> payloadArchiveHoldingAttachments(
      byte[] export, String name, boolean repeated) throws Exception {
    return Map.of(
        "bundle.zip",
        zipHoldingAttachments(Map.of("payload.json", export), name, repeated),
        name,
        encrypted(Map.of("beside.bin", spaces(1))));
  }

  /** Empty entries whose names add up to {@code room} characters, or one past it. */
  private static Map<String, byte[]> entriesNamedUpTo(int room, boolean past) {
    int fillers = MAX_ENTRIES / 2;
    int nameLength = room / fillers;
    Map<String, byte[]> entries = new LinkedHashMap<>();
    for (int i = 1; i < fillers; i++) {
      entries.put(String.format("%0" + nameLength + "d", i), new byte[0]);
    }
    int lastLength = room - (fillers - 1) * nameLength + (past ? 1 : 0);
    entries.put(String.format("%0" + lastLength + "d", 0), new byte[0]);
    return entries;
  }

  private static Map<String, byte[]> files(int count, int size) {
    Map<String, byte[]> files = new LinkedHashMap<>();
    for (int i = 0; i < count; i++) {
      files.put("file-" + i + ".bin", spaces(size));
    }
    return files;
  }

  /** A top-level entry that brings the bytes of the whole import to the limit, or one past it. */
  private static byte[] bringingTotalToLimit(
      Map<String, byte[]> entries, int readBeyondEntries, boolean past) {
    return spaces(MAX_TOTAL - sizeOf(entries) - readBeyondEntries + (past ? 1 : 0));
  }

  /**
   * An archive that holds no payload, then a payload archive, whose payload entry comes first or
   * last: what the first one expands to, the entries of the second one, and the entries above it
   * together reach the entry count or the total size up to its limit, or one past it.
   */
  private static Map<String, byte[]> probedArchiveBesidePayloadArchive(
      byte[] export, boolean payloadFirst, boolean bySize, boolean past) throws Exception {
    int probedFiles = bySize ? 2 : 4;
    int fillers = bySize ? 1 : MAX_ENTRIES - 7 + (past ? 1 : 0);
    int fillerSize = bySize ? MAX_ENTRY : 1;
    Map<String, byte[]> payload = new LinkedHashMap<>();
    if (payloadFirst) {
      payload.put("payload.json", export);
    }
    payload.putAll(files(fillers, fillerSize));
    if (!payloadFirst) {
      payload.put("payload.json", export);
    }
    Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put("probed.zip", zip(files(probedFiles, fillerSize)));
    entries.put("bundle.zip", zip(payload));
    if (bySize) {
      int expanded = export.length + (probedFiles + fillers) * MAX_ENTRY;
      entries.put("tune.bin", bringingTotalToLimit(entries, expanded, past));
    }
    return entries;
  }

  /**
   * Two archives that hold no payload, which only the typing reads: what they expand to and the
   * entries of the genuine export reach the entry count or the total size, or one past it.
   */
  private static Map<String, byte[]> probedArchives(
      Map<String, byte[]> genuine, boolean bySize, boolean past) throws Exception {
    int probedEntries = MAX_ENTRIES - genuine.size() - 2 + (past ? 1 : 0);
    Map<String, byte[]> archives = new LinkedHashMap<>();
    int expanded = 0;
    for (int archive = 0; archive < 2; archive++) {
      int count = bySize ? 2 - archive : probedEntries / 2 + archive * (probedEntries % 2);
      expanded += count * MAX_ENTRY;
      archives.put("probed-" + archive + ".zip", zip(files(count, bySize ? MAX_ENTRY : 1)));
    }
    if (bySize) {
      Map<String, byte[]> read = new LinkedHashMap<>(genuine);
      read.putAll(archives);
      archives.put("tune.bin", bringingTotalToLimit(read, expanded, past));
    }
    return archives;
  }

  /** A nested payload archive whose entries reach the entry limit, or one past it. */
  private static Map<String, byte[]> payloadArchiveAtCount(
      byte[] export, boolean payloadFirst, boolean past) throws Exception {
    Map<String, byte[]> bundle = new LinkedHashMap<>();
    if (payloadFirst) {
      bundle.put("payload.json", export);
    }
    int nestedEntries = MAX_ENTRIES - 1 + (past ? 1 : 0);
    while (bundle.size() < nestedEntries - (payloadFirst ? 0 : 1)) {
      bundle.put("filler-" + bundle.size() + ".bin", spaces(1));
    }
    if (!payloadFirst) {
      bundle.put("payload.json", export);
    }
    return Map.of("bundle.zip", zip(bundle));
  }

  /** Encrypted attachments of {@code count} entries, the first one held for a document. */
  private static byte[] encryptedAttachments(int count, String entryKey, String content)
      throws Exception {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put(entryKey, content.getBytes(StandardCharsets.UTF_8));
    while (files.size() < count) {
      files.put("filler-" + files.size() + ".bin", spaces(1));
    }
    return encrypted(files);
  }

  /** The scenario export of {@code document}, held by {@code attachments}. */
  private byte[] exportHeldBy(byte[] attachments, ArchiveDocument document) throws Exception {
    return archives
        .scenarioArchive(
            Route.SCENARIO.exportedName,
            List.of(document),
            Map.of("attachments.zip", attachments),
            root -> {})
        .getBytes();
  }

  private static ArchiveDocument documentHeldBy(String entryKey) {
    return new ArchiveDocument(
        UUID.randomUUID().toString(), "attachment-" + UUID.randomUUID() + ".txt", entryKey);
  }

  private static byte[] startingWith(byte[] marker, byte[] archive) {
    byte[] file = Arrays.copyOf(marker, marker.length + archive.length);
    System.arraycopy(archive, 0, file, marker.length, archive.length);
    return file;
  }

  /**
   * The archive in a file of {@code size} bytes, behind spaces or ahead of them: a reader of the
   * whole file finds the archive from its end, a stream reader from its start.
   */
  private static byte[] sizedFile(byte[] archive, int size, boolean archiveLast) {
    byte[] file = spaces(size);
    System.arraycopy(archive, 0, file, archiveLast ? size - archive.length : 0, archive.length);
    return file;
  }

  /** The dashboard export, its document, an entry ahead of it or its file at a limit or past it. */
  private static byte[] rootTypeArchive(RootRead read, boolean past) throws Exception {
    Map<String, byte[]> export = exportEntries(DASHBOARD_EXPORT);
    if (read == RootRead.ARCHIVE_FILE_SIZE) {
      return sizedFile(zip(export), MAX_ARCHIVE + (past ? 1 : 0), false);
    }
    int size = MAX_ENTRY + (past ? 1 : 0);
    Map<String, byte[]> entries = new LinkedHashMap<>();
    if (read == RootRead.ENTRY_NAMES_AHEAD_OF_DOCUMENT) {
      // The document is the first entry of the export: its name counts with the names ahead of it.
      String documentName = export.keySet().iterator().next();
      entries.putAll(
          entriesNamedUpTo(
              Math.toIntExact(MAX_ENTRIES * HEADER_BYTES_PER_ENTRY) - documentName.length(), past));
      entries.putAll(export);
    } else if (read == RootRead.ENTRY_AHEAD_OF_DOCUMENT) {
      entries.put("ahead.bin", spaces(size));
      entries.putAll(export);
    } else {
      export.forEach((name, content) -> entries.put(name, padded(content, size)));
    }
    return zip(entries);
  }

  /** Runs {@code whileOpen} before the transaction of the root type read ends. */
  private void readRootTypeInOwnTransaction(byte[] archive, Runnable whileOpen) {
    TransactionTemplate ownTransaction = new TransactionTemplate(transactionManager);
    ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    ownTransaction.executeWithoutResult(
        status -> {
          try {
            zipJsonApi.readRootType(new MockMultipartFile("file", "export.zip", null, archive));
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          whileOpen.run();
        });
  }

  /** Runs {@code act} while another import, on another thread, holds every slot. */
  private <T> T whileAnotherImportHoldsEverySlot(Callable<T> act) throws Exception {
    byte[] otherArchive = rootTypeArchive(RootRead.DOCUMENT, false);
    CountDownLatch slotHeld = new CountDownLatch(1);
    CountDownLatch actDone = new CountDownLatch(1);
    CompletableFuture<Void> otherImport =
        CompletableFuture.runAsync(
            () ->
                readRootTypeInOwnTransaction(
                    otherArchive,
                    () -> {
                      slotHeld.countDown();
                      if (!Uninterruptibles.awaitUninterruptibly(actDone, 30, SECONDS)) {
                        throw new IllegalStateException("The import under test did not return");
                      }
                    }));
    otherImport.whenComplete((done, error) -> slotHeld.countDown());
    try {
      assertTrue(slotHeld.await(30, SECONDS));
      return act.call();
    } finally {
      actDone.countDown();
      otherImport.get(30, SECONDS);
    }
  }

  private void upload(UploadPath path, MockMultipartFile file) throws IOException {
    switch (path) {
      case ROOT_TYPE -> zipJsonApi.readRootType(file);
      case IMPORT -> zipJsonApi.handleImport(file, "custom_dashboard_name", null, d -> d, tenantA);
      case IMPORT_OF_TYPES ->
          zipJsonApi.handleImport(
              file, "custom_dashboard_name", null, d -> d, tenantA, ImportTypes.ANY);
    }
  }

  /** A payload archive nested in the import, holding the export and one more archive. */
  private static Map<String, byte[]> nested(String name, byte[] archive, byte[] export)
      throws Exception {
    Map<String, byte[]> bundle = new LinkedHashMap<>();
    bundle.put("payload.json", export);
    bundle.put(name, archive);
    return Map.of("bundle.zip", zip(bundle));
  }

  /** The staged archive files of the imports that start with {@code marker}. */
  private static List<Path> stagedFilesStartingWith(byte[] marker) throws IOException {
    try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      return files
          .filter(file -> file.getFileName().toString().startsWith(STAGED_ARCHIVE_PREFIX))
          .filter(file -> startsWith(file, marker))
          .toList();
    }
  }

  private static boolean startsWith(Path file, byte[] marker) {
    try (InputStream content = Files.newInputStream(file)) {
      return Arrays.equals(content.readNBytes(marker.length), marker);
    } catch (IOException removed) {
      // Another import removed its staged file meanwhile.
      return false;
    }
  }

  /** Imports the archive as the platform does, in tenant A, and returns what it threw. */
  private Throwable importAsThePlatform(InputStream archive) {
    return catchThrowable(
        () ->
            importService.handleInputStreamFileImport(
                TxCtx.forTenant(tenantA),
                archive,
                null,
                null,
                null,
                null,
                IMPORTED_OBJECT_NAME_SUFFIX));
  }

  private long documentCount() {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantA), documentRepository::count);
  }

  private MockHttpServletResponse importArchive(Route route, byte[] archive) throws Exception {
    String uri = route.uri.replace("{" + TENANT_ID_PATH_VARIABLE + "}", tenantA) + "/import";
    MockMultipartFile file =
        new MockMultipartFile("file", "export.zip", "application/zip", archive);
    return mvc.perform(multipart(uri).file(file).with(csrf())).andReturn().getResponse();
  }

  private List<String> withImported(List<String> before, Route route) {
    return Stream.concat(
            before.stream(), Stream.of(route.exportedName + IMPORTED_OBJECT_NAME_SUFFIX))
        .sorted()
        .toList();
  }

  /** The names of the objects of the route's kind in tenant A, read in the scope of tenant A. */
  private List<String> storedNames(Route route) throws Exception {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantA),
        () ->
            route.export.equals(SCENARIO_EXPORT)
                ? scenarioRepository.findAll().stream().map(Scenario::getName).sorted().toList()
                : StreamSupport.stream(customDashboardRepository.findAll().spliterator(), false)
                    .map(CustomDashboard::getName)
                    .sorted()
                    .toList());
  }

  @Nested
  @DisplayName("Refused: an archive past one limit")
  class Refused {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.importer.ImportArchiveLimitsApiTest#routesAndShapes")
    @DisplayName("an archive past one limit answers 400 and creates nothing")
    void given_archivePastALimit_should_answerBadRequestAndCreateNothing(Route route, Shape shape)
        throws Exception {
      // Arrange
      byte[] archive = archive(route, shape, true);
      List<String> before = storedNames(route);

      // Act
      MockHttpServletResponse response = importArchive(route, archive);

      // Assert
      assertEquals(400, response.getStatus());
      assertThatJson(response.getContentAsString()).node("message").isString();
      assertEquals(before, storedNames(route));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RootRead.class)
    @DisplayName("the root type read of an archive past a limit is refused")
    void given_archivePastALimit_should_refuseTheRootTypeRead(RootRead read) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, rootTypeArchive(read, true));

      // Act
      Throwable refused = catchThrowable(() -> zipJsonApi.readRootType(file));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
    }

    @Test
    @DisplayName(
        "a platform import stops reading a stream past the archive file size, no copy kept")
    void given_streamPastTheArchiveFileSize_should_stopReadingAndKeepNoCopy() throws Exception {
      // Arrange
      byte[] marker = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
      byte[] content = new byte[2 * MAX_ARCHIVE];
      System.arraycopy(marker, 0, content, 0, marker.length);
      ByteArrayInputStream source = new ByteArrayInputStream(content);

      // Act
      Throwable refused = importAsThePlatform(source);

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
      assertTrue(source.available() > 0);
      assertEquals(List.of(), stagedFilesStartingWith(marker));
    }

    @Test
    @DisplayName("a dashboard archive past a limit leaves the enclosing transaction committable")
    void given_dashboardArchivePastALimit_should_leaveTheEnclosingTransactionCommittable()
        throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile(
              "file", "export.zip", null, archive(Route.DASHBOARD, Shape.TOTAL_SIZE, true));
      Throwable[] refused = new Throwable[1];

      // Act
      boolean rollbackOnly =
          new TransactionTemplate(transactionManager)
              .execute(
                  status -> {
                    refused[0] =
                        catchThrowable(
                            () ->
                                zipJsonApi.handleImport(
                                    file, "custom_dashboard_name", null, d -> d, tenantA));
                    return status.isRollbackOnly();
                  });

      // Assert
      assertFalse(rollbackOnly);
      assertInstanceOf(ImportArchiveLimitException.class, refused[0]);
    }

    @ParameterizedTest(name = "more entries than the limit on their own: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("encrypted attachments past the entry count are refused, nothing stored")
    void given_encryptedAttachmentsPastTheEntryCount_should_refuseThemAndStoreNothing(
        boolean pastOnTheirOwn) throws Exception {
      // Arrange
      String content = "held-" + UUID.randomUUID();
      ArchiveDocument document = documentHeldBy("held.txt");
      // Past the limit on their own, the attachments have no end record: only a count made before
      // the file is opened gives the entry limit.
      byte[] attachments =
          pastOnTheirOwn
              ? withoutEndRecord(
                  encryptedAttachments(MAX_ENTRIES + 1, document.entryKey(), content))
              : encryptedAttachments(ENTRIES_LEFT + 1, document.entryKey(), content);
      byte[] archive = exportHeldBy(attachments, document);
      storedFile = contentName(content);

      // Act
      Throwable refused = importAsThePlatform(new ByteArrayInputStream(archive));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
      assertEquals(Optional.empty(), archives.storedObject(tenantA, storedFile));
    }

    @Test
    @DisplayName("encrypted attachments with no end record are refused and store nothing")
    void given_encryptedAttachmentsWithoutAnEnd_should_refuseTheImportAndStoreNothing()
        throws Exception {
      // Arrange
      byte[] marker = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
      byte[] attachments = withoutEndRecord(encrypted(Map.of("held.txt", spaces(1))));
      byte[] archive = exportHeldBy(startingWith(marker, attachments), documentHeldBy("held.txt"));
      List<String> before = storedNames(Route.SCENARIO);
      long documentsBefore = documentCount();

      // Act
      Throwable refused = importAsThePlatform(new ByteArrayInputStream(archive));

      // Assert
      assertInstanceOf(IOException.class, refused);
      assertEquals(before, storedNames(Route.SCENARIO));
      assertEquals(documentsBefore, documentCount());
      assertEquals(List.of(), stagedFilesStartingWith(marker));
    }
  }

  @Nested
  @DisplayName("Source stream: closed when the archive cannot be staged")
  class SourceStream {

    @ParameterizedTest(name = "closing fails: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("a staging file that cannot be created closes the source and throws its failure")
    void given_stagingThatFails_should_closeTheSourceAndThrowTheFailure(boolean closingFails)
        throws Exception {
      // Arrange
      IOException stagingFailure = new IOException("The staging file cannot be created");
      doThrow(stagingFailure).when(archiveReader).createStaging(anyString());
      AtomicBoolean closed = new AtomicBoolean();
      InputStream source =
          new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws IOException {
              closed.set(true);
              if (closingFails) {
                throw new IOException("The source failed to close");
              }
            }
          };

      // Act
      Throwable failed = importAsThePlatform(source);

      // Assert
      assertTrue(closed.get());
      assertSame(stagingFailure, failed);
      assertEquals(closingFails ? 1 : 0, failed.getSuppressed().length);
    }
  }

  @Nested
  @DisplayName("Accepted: the same archive within the limits")
  class Accepted {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.importer.ImportArchiveLimitsApiTest#routesAndShapes")
    @DisplayName("an archive within the limits imports and creates its object")
    void given_archiveWithinTheLimits_should_importIt(Route route, Shape shape) throws Exception {
      // Arrange
      byte[] archive = archive(route, shape, false);
      List<String> before = storedNames(route);

      // Act
      MockHttpServletResponse response = importArchive(route, archive);

      // Assert
      assertEquals(200, response.getStatus());
      assertEquals(withImported(before, route), storedNames(route));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RootRead.class)
    @DisplayName("the root type read of an archive at a limit names it")
    void given_archiveAtALimit_should_readTheRootType(RootRead read) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, rootTypeArchive(read, false));

      // Act
      String type = zipJsonApi.readRootType(file);

      // Assert
      assertEquals(GenericJsonApiIUtils.resolveType(CustomDashboard.class), type);
    }

    @Test
    @DisplayName("encrypted attachments at the entry count import and store the document they hold")
    void given_encryptedAttachmentsAtTheEntryCount_should_importThemAndStoreTheirDocument()
        throws Exception {
      // Arrange
      String content = "held-" + UUID.randomUUID();
      ArchiveDocument document = documentHeldBy("held-" + UUID.randomUUID() + ".txt");
      byte[] archive =
          exportHeldBy(encryptedAttachments(ENTRIES_LEFT, document.entryKey(), content), document);
      List<String> before = storedNames(Route.SCENARIO);
      storedFile = contentName(content);

      // Act
      Throwable failed = importAsThePlatform(new ByteArrayInputStream(archive));

      // Assert
      assertNull(failed);
      assertEquals(withImported(before, Route.SCENARIO), storedNames(Route.SCENARIO));
      assertEquals(Optional.of(content), archives.storedContent(tenantA, document.name()));
      assertEquals(Optional.of(content), archives.storedObject(tenantA, storedFile));
    }
  }

  @Nested
  @DisplayName("Imports at once: within the configured number")
  class ImportsAtOnce {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Route.class)
    @DisplayName("while another import holds every slot, an import answers 429 and creates nothing")
    void given_everySlotHeldByAnotherImport_should_answerTooManyRequestsAndCreateNothing(
        Route route) throws Exception {
      // Arrange
      byte[] archive = zip(exportEntries(route.export));
      List<String> before = storedNames(route);

      // Act
      MockHttpServletResponse response =
          whileAnotherImportHoldsEverySlot(() -> importArchive(route, archive));

      // Assert
      assertEquals(429, response.getStatus());
      assertThatJson(response.getContentAsString()).node("message").isString();
      assertEquals(before, storedNames(route));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Route.class)
    @DisplayName("while another import holds every slot, an archive past the file size answers 400")
    void given_everySlotHeldAndArchivePastTheFileSize_should_answerBadRequestAndCreateNothing(
        Route route) throws Exception {
      // Arrange
      byte[] archive = archive(route, Shape.ARCHIVE_FILE_SIZE, true);
      List<String> before = storedNames(route);

      // Act
      MockHttpServletResponse response =
          whileAnotherImportHoldsEverySlot(() -> importArchive(route, archive));

      // Assert
      assertEquals(400, response.getStatus());
      assertEquals(before, storedNames(route));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(UploadPath.class)
    @DisplayName("while another import holds every slot, an upload past the file size is refused")
    void given_everySlotHeldAndUploadPastTheFileSize_should_refuseTheSizeOnEveryUploadPath(
        UploadPath path) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, new byte[MAX_ARCHIVE + 1]);

      // Act
      Throwable refused =
          whileAnotherImportHoldsEverySlot(() -> catchThrowable(() -> upload(path, file)));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(UploadPath.class)
    @DisplayName("while another import holds every slot, an upload within the file size is refused")
    void given_everySlotHeldAndUploadWithinTheFileSize_should_refuseTheCapacityOnEveryUploadPath(
        UploadPath path) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, new byte[MAX_ARCHIVE]);

      // Act
      Throwable refused =
          whileAnotherImportHoldsEverySlot(() -> catchThrowable(() -> upload(path, file)));

      // Assert
      assertInstanceOf(ImportCapacityReachedException.class, refused);
    }

    @Test
    @DisplayName(
        "an import in a new transaction is refused while the outer one holds the only slot")
    void given_outerTransactionHoldsTheOnlySlot_should_refuseAnImportInANewTransaction()
        throws Exception {
      // Arrange
      byte[] archive = rootTypeArchive(RootRead.DOCUMENT, false);
      zipJsonApi.readRootType(new MockMultipartFile("file", "export.zip", null, archive));

      // Act
      Throwable inner = catchThrowable(() -> readRootTypeInOwnTransaction(archive, () -> {}));

      // Assert
      assertInstanceOf(ImportCapacityReachedException.class, inner);
      assertDoesNotThrow(
          () ->
              zipJsonApi.readRootType(new MockMultipartFile("file", "export.zip", null, archive)));
    }

    @Test
    @DisplayName("while another import holds every slot, a scenario import of the platform runs")
    void given_everySlotHeldByAnotherImport_should_runTheImportOfThePlatform() throws Exception {
      // Arrange
      byte[] archive = zip(exportEntries(SCENARIO_EXPORT));
      List<String> before = storedNames(Route.SCENARIO);

      // Act
      Throwable refused =
          whileAnotherImportHoldsEverySlot(
              () -> importAsThePlatform(new ByteArrayInputStream(archive)));

      // Assert
      assertNull(refused);
      assertEquals(withImported(before, Route.SCENARIO), storedNames(Route.SCENARIO));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.importer.ImportArchiveLimitsApiTest#routesAndEndings")
    @DisplayName("once the transaction of the other import ends, an import creates its object")
    void given_otherImportEnded_should_importIt(Route route, Ending ending) throws Exception {
      // Arrange
      byte[] archive = zip(exportEntries(route.export));
      byte[] otherArchive = rootTypeArchive(RootRead.DOCUMENT, false);
      IllegalStateException afterAdmission = new IllegalStateException("fails after the read");
      Runnable otherWork =
          ending == Ending.ROLLED_BACK_ON_ERROR
              ? () -> {
                throw afterAdmission;
              }
              : () -> {};
      List<String> before = storedNames(route);
      Throwable otherError =
          catchThrowable(() -> readRootTypeInOwnTransaction(otherArchive, otherWork));

      // Act
      MockHttpServletResponse response = importArchive(route, archive);

      // Assert
      assertSame(ending == Ending.ROLLED_BACK_ON_ERROR ? afterAdmission : null, otherError);
      assertEquals(200, response.getStatus());
      assertEquals(withImported(before, route), storedNames(route));
    }
  }
}

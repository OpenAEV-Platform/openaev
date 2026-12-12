package io.openaev.importer;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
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
import static io.openaev.service.ImportService.ZIP_PASSWORD;
import static io.openaev.utils.constants.Constants.IMPORTED_OBJECT_NAME_SUFFIX;
import static java.util.concurrent.TimeUnit.SECONDS;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.jsonapi.GenericJsonApiIUtils;
import io.openaev.jsonapi.ZipJsonApi;
import io.openaev.service.ImportService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.ZipUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Each shape is built twice from a genuine export: within the limits, where it imports, and past
 * one limit, where it is refused. Every shape reaches a different read of the import first. One
 * import runs at a time: another one in flight holds the only slot.
 */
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

  /** The limit a shape reaches, and the entry that reaches it. */
  enum Shape {
    ENTRY_SIZE_ATTACHMENT,
    TOTAL_SIZE,
    ENTRY_COUNT,
    ENTRY_COUNT_DIRECTORIES,
    // Read by the dashboard import only.
    ENTRY_NAMES,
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
    ARCHIVE_FILE_SIZE
  }

  /** The entry of a root type read that reaches the entry limit. */
  enum RootRead {
    DOCUMENT,
    ENTRY_AHEAD_OF_DOCUMENT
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
  @Autowired private PlatformTransactionManager transactionManager;

  private String tenantA;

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
                            Shape.ENTRY_COUNT_DIRECTORIES)
                        .map(shape -> Arguments.of(route, shape)));
    Stream<Arguments> dashboardOnly =
        Stream.of(Route.DASHBOARD, Route.DASHBOARD_IN_TENANT)
            .map(route -> Arguments.of(route, Shape.ENTRY_NAMES));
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

  /**
   * An archive of two stored files, each under the entry limit, the archive itself past it or
   * within it. Stored spaces compress well where the archive is nested, so only its own read
   * expands it.
   */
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
      case ENTRY_NAMES -> {
        // Empty entries with long distinct names: the names of all the entries add up to the
        // names limit, or one character past it.
        int fillers = MAX_ENTRIES / 2;
        int room =
            Math.toIntExact(MAX_ENTRIES * HEADER_BYTES_PER_ENTRY)
                - entries.keySet().stream().mapToInt(String::length).sum();
        int nameLength = room / fillers;
        for (int i = 1; i < fillers; i++) {
          entries.put(String.format("%0" + nameLength + "d", i), new byte[0]);
        }
        int lastLength = room - (fillers - 1) * nameLength + (past ? 1 : 0);
        entries.put(String.format("%0" + lastLength + "d", 0), new byte[0]);
      }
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
      case ARCHIVE_FILE_SIZE -> {
        return behindStub(zip(entries), MAX_ARCHIVE + (past ? 1 : 0));
      }
    }
    return zip(entries);
  }

  /**
   * A payload archive nested in the import, payload.json first or last: the import counts the
   * archive and each of its entries, the entry limit in all or one past it.
   */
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

  /** The archive behind a stub of spaces, in a file of {@code size} bytes. */
  private static byte[] behindStub(byte[] archive, int size) {
    byte[] file = spaces(size);
    System.arraycopy(archive, 0, file, size - archive.length, archive.length);
    return file;
  }

  /** The dashboard export, its document or an entry ahead of it past the entry limit or at it. */
  private static byte[] rootTypeArchive(RootRead read, boolean past) throws Exception {
    Map<String, byte[]> export = exportEntries(DASHBOARD_EXPORT);
    int size = MAX_ENTRY + (past ? 1 : 0);
    Map<String, byte[]> entries = new LinkedHashMap<>();
    if (read == RootRead.ENTRY_AHEAD_OF_DOCUMENT) {
      entries.put("ahead.bin", spaces(size));
      entries.putAll(export);
    } else {
      export.forEach((name, content) -> entries.put(name, padded(content, size)));
    }
    return zip(entries);
  }

  /**
   * Reads the root type of an archive in a transaction of its own, as a threat arsenal import does
   * first, and runs {@code whileOpen} before that transaction ends.
   */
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
                      Uninterruptibles.awaitUninterruptibly(actDone);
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

  /** A payload archive nested in the import, holding the export and one more archive. */
  private static Map<String, byte[]> nested(String name, byte[] archive, byte[] export)
      throws Exception {
    Map<String, byte[]> bundle = new LinkedHashMap<>();
    bundle.put("payload.json", export);
    bundle.put(name, archive);
    return Map.of("bundle.zip", zip(bundle));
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
    @DisplayName("the root type read of an archive with an entry past the entry limit is refused")
    void given_entryPastTheEntryLimit_should_refuseTheRootTypeRead(RootRead read) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, rootTypeArchive(read, true));

      // Act
      Throwable refused = catchThrowable(() -> zipJsonApi.readRootType(file));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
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
    @DisplayName("the root type read of an archive with its entries at the entry limit names it")
    void given_entriesAtTheEntryLimit_should_readTheRootType(RootRead read) throws Exception {
      // Arrange
      MockMultipartFile file =
          new MockMultipartFile("file", "export.zip", null, rootTypeArchive(read, false));

      // Act
      String type = zipJsonApi.readRootType(file);

      // Assert
      assertEquals(GenericJsonApiIUtils.resolveType(CustomDashboard.class), type);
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

    @Test
    @DisplayName("while another import holds every slot, a scenario import of the platform runs")
    void given_everySlotHeldByAnotherImport_should_runTheImportOfThePlatform() throws Exception {
      // Arrange
      byte[] archive = zip(exportEntries(SCENARIO_EXPORT));
      List<String> before = storedNames(Route.SCENARIO);

      // Act
      Throwable refused =
          whileAnotherImportHoldsEverySlot(
              () ->
                  catchThrowable(
                      () ->
                          importService.handleInputStreamFileImport(
                              TxCtx.forTenant(tenantA),
                              new ByteArrayInputStream(archive),
                              null,
                              null,
                              null,
                              null,
                              IMPORTED_OBJECT_NAME_SUFFIX)));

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
      byte[] otherArchive =
          rootTypeArchive(RootRead.DOCUMENT, ending == Ending.ROLLED_BACK_ON_ERROR);
      List<String> before = storedNames(route);
      Throwable otherError =
          catchThrowable(() -> readRootTypeInOwnTransaction(otherArchive, () -> {}));

      // Act
      MockHttpServletResponse response = importArchive(route, archive);

      // Assert
      assertEquals(ending == Ending.ROLLED_BACK_ON_ERROR, otherError != null);
      assertEquals(200, response.getStatus());
      assertEquals(withImported(before, route), storedNames(route));
    }
  }
}

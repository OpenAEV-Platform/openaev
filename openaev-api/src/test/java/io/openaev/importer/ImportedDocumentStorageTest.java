package io.openaev.importer;

import static io.openaev.importer.ScenarioArchiveTestSupport.contentName;
import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.atomic_testing.AtomicTestingApi.TENANT_ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Document;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.importer.ScenarioArchiveTestSupport.ArchiveDocument;
import io.openaev.service.FileService;
import io.openaev.service.ImportService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.composers.DocumentComposer;
import io.openaev.utils.fixtures.files.PlainTextFile;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Archive import stores each document under the name of its bytes")
class ImportedDocumentStorageTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String TENANT_SCENARIO_IMPORT_URI = TENANT_SCENARIO_URI + "/import";

  @Autowired private MockMvc mvc;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private FileService fileService;
  @Autowired private ImportService importService;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private ScenarioArchiveTestSupport archives;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private final List<StoredFile> storedFiles = new ArrayList<>();

  @BeforeEach
  void resetComposers() {
    documentComposer.reset();
  }

  @AfterEach
  void removeStoredFiles() throws Exception {
    for (StoredFile file : storedFiles) {
      fileService.deleteFile(file.tenantId(), file.name());
    }
    storedFiles.clear();
  }

  static Stream<String> importRoutes() {
    return Stream.of(
            SCENARIO_URI,
            TENANT_SCENARIO_URI,
            EXERCISE_URI,
            TENANT_EXERCISE_URI,
            ATOMIC_TESTING_URI,
            TENANT_ATOMIC_TESTING_URI)
        .map(uri -> uri + "/import");
  }

  @Nested
  @DisplayName("Name of the stored file")
  class StoredFileName {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.importer.ImportedDocumentStorageTest#importRoutes")
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_entryKeyOtherThanItsContentName_should_storeEntryUnderItsContentName(String route)
        throws Exception {
      // Arrange
      String entryContent = "entry-" + UUID.randomUUID();
      String documentName = "entry-" + UUID.randomUUID() + ".txt";
      String entryKey = "renamed-" + UUID.randomUUID() + ".txt";
      track(TENANT, contentName(entryContent));
      track(TENANT, entryKey);

      // Act
      ResultActions result = doImport(route, archive(documentName, entryKey, entryContent));

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument imported = found(documentNamed(TENANT, documentName));
      assertThat(imported.target()).isEqualTo(contentName(entryContent));
      assertThat(imported.content()).isEqualTo(entryContent);
      assertThat(storedObject(TENANT, contentName(entryContent))).contains(entryContent);
      assertThat(storedObject(TENANT, entryKey)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.importer.ImportedDocumentStorageTest#importRoutes")
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_entryKeyEqualToItsContentName_should_storeEntryUnderThatName(String route)
        throws Exception {
      // Arrange
      String entryContent = "entry-" + UUID.randomUUID();
      String documentName = "entry-" + UUID.randomUUID() + ".txt";
      track(TENANT, contentName(entryContent));

      // Act
      ResultActions result =
          doImport(route, archive(documentName, contentName(entryContent), entryContent));

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument imported = found(documentNamed(TENANT, documentName));
      assertThat(imported.target()).isEqualTo(contentName(entryContent));
      assertThat(imported.content()).isEqualTo(entryContent);
    }
  }

  @Nested
  @DisplayName("Documents the import links")
  class LinkedDocuments {

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_entryWithBytesOfATenantDocument_should_linkThatDocument() throws Exception {
      // Arrange
      String content = "stored-" + UUID.randomUUID();
      Document stored = seedDocument(TENANT, content);
      String documentName = "entry-" + UUID.randomUUID() + ".txt";
      MockMultipartFile archive =
          archive(documentName, "renamed-" + UUID.randomUUID() + ".txt", content);

      // Act
      ResultActions result = doImport(TENANT_SCENARIO_IMPORT_URI, archive);

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument linked = found(documentWithId(TENANT, stored.getId()));
      assertThat(linked.scenarioNames()).containsExactly(importedScenarioName(documentName));
      assertThat(linked.name()).isEqualTo(stored.getName());
      assertThat(documentNamed(TENANT, stored.getName())).isPresent();
      assertThat(documentNamed(TENANT, documentName)).isEmpty();
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_entryKeyNamingATenantDocument_should_linkItAndKeepItsBytes() throws Exception {
      // Arrange
      String content = "stored-" + UUID.randomUUID();
      Document stored = seedDocument(TENANT, content);
      String documentName = "entry-" + UUID.randomUUID() + ".txt";
      MockMultipartFile archive =
          archive(documentName, stored.getTarget(), "entry-" + UUID.randomUUID());

      // Act
      ResultActions result = doImport(TENANT_SCENARIO_IMPORT_URI, archive);

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument linked = found(documentWithId(TENANT, stored.getId()));
      assertThat(linked.scenarioNames()).containsExactly(importedScenarioName(documentName));
      assertThat(linked.content()).isEqualTo(content);
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_twoDocumentsNamingOneEntry_should_storeOneDocument() throws Exception {
      // Arrange
      String content = "entry-" + UUID.randomUUID();
      String firstName = "entry-" + UUID.randomUUID() + ".txt";
      String secondName = "entry-" + UUID.randomUUID() + ".txt";
      track(TENANT, contentName(content));
      MockMultipartFile archive =
          archive(List.of(firstName, secondName), "shared-" + UUID.randomUUID() + ".txt", content);

      // Act
      ResultActions result = doImport(TENANT_SCENARIO_IMPORT_URI, archive);

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument first = found(documentNamed(TENANT, firstName));
      assertThat(first.content()).isEqualTo(content);
      assertThat(first.scenarioNames()).containsExactly(importedScenarioName(firstName));
      assertThat(documentNamed(TENANT, secondName)).isEmpty();
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_documentOfAnotherTenantWithSameBytes_should_createOneInTheWriteTenant()
        throws Exception {
      // Arrange
      String tenantB = tenantHelper.createTenant("doc-storage-b").getId();
      String content = "stored-" + UUID.randomUUID();
      Document ofTenantB = seedDocument(tenantB, content);
      String documentName = "entry-" + UUID.randomUUID() + ".txt";
      String entryKey = "renamed-" + UUID.randomUUID() + ".txt";
      track(TENANT, contentName(content));
      track(TENANT, entryKey);

      // Act
      ResultActions result =
          doImport(TENANT_SCENARIO_IMPORT_URI, archive(documentName, entryKey, content));

      // Assert
      result.andExpect(status().is2xxSuccessful());
      StoredDocument imported = found(documentNamed(TENANT, documentName));
      assertThat(imported.id()).isNotEqualTo(ofTenantB.getId());
      assertThat(imported.scenarioNames()).containsExactly(importedScenarioName(documentName));
      assertThat(found(documentWithId(tenantB, ofTenantB.getId())).scenarioNames()).isEmpty();
    }
  }

  @Nested
  @DisplayName("Source of the archive")
  class ArchiveSource {

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_sourceThatFailsToClose_should_storeNothing() throws Exception {
      // Arrange
      String content = "entry-" + UUID.randomUUID();
      track(TENANT, contentName(content));
      InputStream source = sourceOf(content, true);

      // Act
      Throwable failed = catchThrowable(() -> importFrom(source));

      // Assert
      assertThat(failed).isInstanceOf(IOException.class);
      assertThat(storedObject(TENANT, contentName(content))).isEmpty();
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_sourceThatCloses_should_storeTheDocument() throws Exception {
      // Arrange
      String content = "entry-" + UUID.randomUUID();
      track(TENANT, contentName(content));
      InputStream source = sourceOf(content, false);

      // Act
      Throwable failed = catchThrowable(() -> importFrom(source));

      // Assert
      assertThat(failed).isNull();
      assertThat(storedObject(TENANT, contentName(content))).contains(content);
    }
  }

  /** A scenario export holding one document of {@code content}, read from a closable source. */
  private InputStream sourceOf(String content, boolean failsToClose) throws IOException {
    byte[] archive =
        archive(
                "entry-" + UUID.randomUUID() + ".txt",
                "renamed-" + UUID.randomUUID() + ".txt",
                content)
            .getBytes();
    return new ByteArrayInputStream(archive) {
      @Override
      public void close() throws IOException {
        if (failsToClose) {
          throw new IOException("The source failed to close");
        }
      }
    };
  }

  private void importFrom(InputStream source) throws Exception {
    importService.handleInputStreamFileImport(
        TxCtx.forTenant(TENANT),
        source,
        null,
        null,
        null,
        null,
        Constants.IMPORTED_OBJECT_NAME_SUFFIX);
  }

  private record StoredDocument(
      String id, String name, String target, List<String> scenarioNames, String content) {}

  private record StoredFile(String tenantId, String name) {}

  private Document seedDocument(String tenantId, String content) {
    PlainTextFile file = new PlainTextFile(content, contentName(content));
    Document document = DocumentFixture.getDocument(file);
    rowTenantScope.write(
        tenantId,
        () ->
            documentComposer
                .forDocument(document)
                .withTenant(new Tenant(tenantId))
                .withInMemoryFile(file)
                .persist());
    track(tenantId, document.getTarget());
    return document;
  }

  private Optional<StoredDocument> documentWithId(String tenantId, String documentId) {
    return archives.read(
        tenantId,
        () ->
            documentRepository.findById(documentId).map(document -> describe(document, tenantId)));
  }

  private Optional<StoredDocument> documentNamed(String tenantId, String name) {
    return archives.read(
        tenantId,
        () ->
            documentRepository
                .findFirstByNameAndTenantIdOrderByIdAsc(name, tenantId)
                .map(document -> describe(document, tenantId)));
  }

  private StoredDocument describe(Document document, String tenantId) {
    String content =
        fileService.getFile(document, tenantId).map(ScenarioArchiveTestSupport::text).orElse(null);
    List<String> scenarioNames = document.getScenarios().stream().map(Scenario::getName).toList();
    return new StoredDocument(
        document.getId(), document.getName(), document.getTarget(), scenarioNames, content);
  }

  private Optional<String> storedObject(String tenantId, String key) {
    return fileService
        .getFileContainer(tenantId, key)
        .map(container -> ScenarioArchiveTestSupport.text(container.getInputStream()));
  }

  private static StoredDocument found(Optional<StoredDocument> document) {
    assertThat(document).isPresent();
    return document.get();
  }

  private ResultActions doImport(String route, MockMultipartFile archive) throws Exception {
    return mvc.perform(multipart(route, TENANT).file(archive).with(csrf()));
  }

  private MockMultipartFile archive(String documentName, String entryKey, String content)
      throws IOException {
    return archive(List.of(documentName), entryKey, content);
  }

  /**
   * A scenario export whose documents all name one entry; the scenario takes the first document's
   * name so a test can find it.
   */
  private MockMultipartFile archive(List<String> documentNames, String entryKey, String content)
      throws IOException {
    List<ArchiveDocument> documents =
        documentNames.stream()
            .map(name -> new ArchiveDocument(UUID.randomUUID().toString(), name, entryKey))
            .toList();
    return archives.scenarioArchive(
        documentNames.getFirst(), documents, List.of(entryKey), content, root -> {});
  }

  private static String importedScenarioName(String documentName) {
    return documentName + Constants.IMPORTED_OBJECT_NAME_SUFFIX;
  }

  private void track(String tenantId, String key) {
    storedFiles.add(new StoredFile(tenantId, key));
  }
}

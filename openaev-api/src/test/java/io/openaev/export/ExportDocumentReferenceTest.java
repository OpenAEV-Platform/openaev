package io.openaev.export;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectRepository;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.DocumentComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.ZipUtils;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("References to the documents of an export archive")
class ExportDocumentReferenceTest extends ExportArchiveTestBase {

  // A plain stored target equal to the hashed entry name of TARGET_ABSOLUTE.
  private static final String TARGET_NAMED_LIKE_A_HASH =
      DigestUtils.sha256Hex(TARGET_ABSOLUTE) + ".txt";
  private static final String PLAIN_CONTENT = "content of the plain target";
  private static final String TEXT_ARGUMENT_VALUE = "/tmp/report.txt";

  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectorContractComposer injectorContractComposer;

  @BeforeEach
  void reset() {
    injectorContractComposer.reset();
  }

  /** The content of an entry; an absent entry reads as an empty content. */
  private static String contentOf(byte[] entry) {
    return entry == null ? "" : new String(entry, StandardCharsets.UTF_8);
  }

  /** An inject with a text argument named {@code document_target}, which a payload may declare. */
  private InjectComposer.Composer textArgumentInject(String value) {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setContent(mapper.createObjectNode().put(DOCUMENT_TARGET, value));
    return injectComposer
        .forInject(inject)
        .withInjectorContract(
            injectorContractComposer.forInjectorContract(
                InjectorContractFixture.createDefaultInjectorContract()));
  }

  /** Seeds such an inject and a document stored under the text of its argument. */
  private Seeded seedTextArgument(Kind kind) {
    return seed(
        kind,
        "Text argument",
        textArgumentInject(TEXT_ARGUMENT_VALUE),
        document(TEXT_ARGUMENT_VALUE, CONTENT));
  }

  /** A new scenario to import injects into. */
  private String createDestinationScenario() {
    return scenarioComposer
        .forScenario(ScenarioFixture.createDefaultCrisisScenario())
        .persist()
        .get()
        .getId();
  }

  /** The import route of the archive of a kind: a new scenario or simulation, or new injects. */
  private String importUri(Kind kind) {
    return kind == Kind.INJECT
        ? SCENARIO_URI + "/" + createDestinationScenario() + "/injects/import"
        : newObjectImportUri(kind);
  }

  @Nested
  @DisplayName("Documents of one archive")
  class Documents {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_targetNamedLikeTheHashedNameOfAnother_should_writeEachDocumentUnderItsOwnEntry(
        Kind kind) throws Exception {
      // Arrange
      DocumentComposer.Composer withPath = document(TARGET_ABSOLUTE, CONTENT);
      DocumentComposer.Composer namedLikeAHash = document(TARGET_NAMED_LIKE_A_HASH, PLAIN_CONTENT);
      Seeded seeded =
          seed(
              kind,
              "Two documents",
              injectComposer.forInject(InjectFixture.getDefaultInject()),
              withPath,
              namedLikeAHash);
      Map<String, String> contentByName =
          Map.of(withPath.get().getName(), CONTENT, namedLikeAHash.get().getName(), PLAIN_CONTENT);

      // Act
      byte[] archive = export(seeded).getContentAsByteArray();

      // Assert
      Map<String, byte[]> entries = ZipUtils.extractAllFilesFromZip(archive);
      JsonNode documents = mapper.readTree(entries.get(kind.jsonEntry)).path(kind.documentsField);
      Map<String, String> exportedContentByName =
          StreamSupport.stream(documents.spliterator(), false)
              .collect(
                  Collectors.toMap(
                      doc -> doc.path("document_name").textValue(),
                      doc -> contentOf(entries.get(doc.path(DOCUMENT_TARGET).textValue()))));
      assertThat(exportedContentByName)
          .as("content of the entry each exported document references")
          .isEqualTo(contentByName);
      assertThat(contentOf(entries.get(TARGET_NAMED_LIKE_A_HASH)))
          .as("a plain stored target is its own entry name")
          .isEqualTo(PLAIN_CONTENT);
    }
  }

  @Nested
  @DisplayName("Text argument named like the document field")
  class TextArgument {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_textArgumentNamedDocumentTarget_should_exportItsValue(Kind kind) throws Exception {
      // Arrange
      Seeded seeded = seedTextArgument(kind);

      // Act
      byte[] archive = export(seeded).getContentAsByteArray();

      // Assert
      Map<String, byte[]> entries = ZipUtils.extractAllFilesFromZip(archive);
      List<JsonNode> contents =
          mapper.readTree(entries.get(kind.jsonEntry)).findValues("inject_content");
      assertThat(contents).as("exported inject contents").hasSize(1);
      assertThatJson(contents.get(0))
          .node(DOCUMENT_TARGET)
          .isString()
          .isEqualTo(TEXT_ARGUMENT_VALUE);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_textArgumentNamedDocumentTarget_should_importItsValue() throws Exception {
      // Arrange
      byte[] archive = export(seedTextArgument(Kind.INJECT)).getContentAsByteArray();
      String destinationId = createDestinationScenario();

      // Act
      importArchive(SCENARIO_URI + "/" + destinationId + "/injects/import", archive);

      // Assert
      entityManager.flush();
      entityManager.clear();
      List<String> importedContents =
          tenantTx.executeOnCurrentTransaction(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              () ->
                  injectRepository.findByScenarioId(destinationId).stream()
                      .map(inject -> inject.getContent().toString())
                      .toList());
      assertThat(importedContents).as("injects imported into the scenario").hasSize(1);
      assertThatJson(importedContents.get(0))
          .node(DOCUMENT_TARGET)
          .isString()
          .isEqualTo(TEXT_ARGUMENT_VALUE);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_textArgumentNamedLikeTheJsonEntry_should_importTheArchiveWithItsValue(Kind kind)
        throws Exception {
      // Arrange
      InjectComposer.Composer inject = textArgumentInject(kind.jsonEntry);
      byte[] archive = export(seed(kind, "Plan", inject)).getContentAsByteArray();
      String exportedInjectId = inject.get().getId();
      String importUri = importUri(kind);

      // Act
      importArchive(importUri, archive);

      // Assert
      entityManager.flush();
      entityManager.clear();
      List<String> importedValues =
          tenantTx.executeOnCurrentTransaction(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              () ->
                  injectRepository.findAll().stream()
                      .filter(imported -> !imported.getId().equals(exportedInjectId))
                      .filter(imported -> imported.getContent() != null)
                      .map(imported -> imported.getContent().path(DOCUMENT_TARGET).asText())
                      .filter(kind.jsonEntry::equals)
                      .toList());
      assertThat(importedValues).as("imported injects holding the text argument").hasSize(1);
    }
  }
}

package io.openaev.importer;

import static io.openaev.jsonapi.GenericJsonApiIUtils.resolveType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Document;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TagRepository;
import io.openaev.jsonapi.GenericJsonApiImporter;
import io.openaev.jsonapi.ImportTypes;
import io.openaev.jsonapi.JsonApiDocument;
import io.openaev.jsonapi.Relationship;
import io.openaev.jsonapi.ResourceIdentifier;
import io.openaev.jsonapi.ResourceObject;
import io.openaev.service.MinioService;
import io.openaev.service.threat_arsenal.ThreatArsenalImportService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The generic JSON:API importer persists documents reflectively and uploads their objects. The
 * {@code tenant_id} of a document is non-nullable and nothing stamps it from the ambient tenant, so
 * the importer must attribute the document to the resolved write tenant and store its object under
 * the same tenant, independently of the ambient {@link TenantContext} of the import thread. This
 * pins both: with the ambient tenant set to a different tenant than the write scope, the row and
 * the object land under the write scope.
 *
 * <p>It does not arm {@code documents}: the attribution is the explicit write tenant (the listener
 * is gone), read back with a native query the statement inspector never rewrites, so arming would
 * not change the outcome.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("The JSON:API importer attributes imported documents to the write tenant")
class DocumentJsonApiImportAttributionTest extends IntegrationTest {

  @Autowired private GenericJsonApiImporter importer;
  @Autowired private MinioService minioService;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private TagRepository tagRepository;

  private String tenantA;
  private String tenantB;

  private final List<String[]> uploadedObjects = new ArrayList<>();

  @BeforeEach
  void seedTwoTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("jsonapi-import-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("jsonapi-import-b").getId();
  }

  @AfterEach
  void clearContext() {
    for (String[] object : uploadedObjects) {
      try {
        minioService.deleteFileForTenant(object[0], object[1]);
      } catch (Exception e) {
        // best-effort cleanup: a missing object must not fail teardown
      }
    }
    uploadedObjects.clear();
    TenantContext.clearCurrentTenant();
  }

  @Test
  @DisplayName("given_ambientTenantDiffersFromWriteScope_should_attributeReflectiveRowToWriteScope")
  @SuppressWarnings("unchecked")
  void given_ambientTenantDiffersFromWriteScope_should_attributeReflectiveRowToWriteScope() {
    // Arrange: a bundle whose root is a document, imported to tenant B while the ambient context is
    // A. A reflectively persisted document with no tenant would violate documents.tenant_id NOT
    // NULL.
    String documentName = "jsonapi-import-doc-" + UUID.randomUUID();
    String target = DigestUtils.md5Hex(documentName) + ".txt";
    ResourceObject data =
        new ResourceObject(
            UUID.randomUUID().toString(),
            "documents",
            Map.of(
                "document_name",
                documentName,
                "document_type",
                "text/plain",
                "document_target",
                target),
            null);
    JsonApiDocument<ResourceObject> doc = new JsonApiDocument<>(data, null);
    TenantContext.setCurrentTenant(tenantA);

    // Act
    importer.handleImportEntity(doc, null, null, tenantB, ImportTypes.ANY);

    // Assert
    assertEquals(
        tenantB,
        rowTenant(documentName),
        "the reflectively imported document must belong to the write scope (B), not the ambient"
            + " tenant (A)");
  }

  @Test
  @DisplayName("given_ambientTenantDiffersFromWriteScope_should_storeImportedObjectUnderWriteScope")
  @SuppressWarnings("unchecked")
  void given_ambientTenantDiffersFromWriteScope_should_storeImportedObjectUnderWriteScope()
      throws Exception {
    // Arrange: an included document resource shaped like the export (type "documents", extras
    // keyed by document_target, read back from the archive as a map), imported to tenant B while
    // the ambient context is A.
    byte[] bytes = ("jsonapi-import-body-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    String target = DigestUtils.md5Hex(new ByteArrayInputStream(bytes)) + ".txt";
    ResourceObject includedDocument =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of("document_name", "original-name.txt", "document_target", target),
            null);
    JsonApiDocument<ResourceObject> doc =
        new JsonApiDocument<>(
            null, List.of(objectMapper.convertValue(includedDocument, Map.class)));
    Map<String, byte[]> extras = Map.of(target, bytes);
    TenantContext.setCurrentTenant(tenantA);

    // Act
    importer.handleImportDocument(doc, extras, tenantB);
    uploadedObjects.add(new String[] {tenantB, target});

    // Assert
    assertEquals(
        1,
        minioService.countObjects(tenantB + "/" + target),
        "the imported object must be stored under the write scope's prefix (B)");
    assertEquals(
        0,
        minioService.countObjects(tenantA + "/" + target),
        "the imported object must not be stored under the ambient tenant's prefix (A)");
  }

  @Test
  @DisplayName("given_targetThatIsNotTheHashOfItsBytes_should_keepTheExistingObject")
  @SuppressWarnings("unchecked")
  void given_targetThatIsNotTheHashOfItsBytes_should_keepTheExistingObject() throws Exception {
    // Arrange: tenant B already stores an object, and a crafted archive reuses its target with
    // other bytes
    byte[] original =
        ("jsonapi-import-original-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    String target = DigestUtils.md5Hex(original) + ".txt";
    minioService.uploadFileForTenant(
        tenantB, target, new ByteArrayInputStream(original), original.length, "text/plain");
    uploadedObjects.add(new String[] {tenantB, target});
    ResourceObject includedDocument =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of("document_target", target),
            null);
    JsonApiDocument<ResourceObject> doc =
        new JsonApiDocument<>(
            null, List.of(objectMapper.convertValue(includedDocument, Map.class)));
    byte[] crafted = "overwritten".getBytes(StandardCharsets.UTF_8);

    // Act
    importer.handleImportDocument(doc, Map.of(target, crafted), tenantB);

    // Assert
    try (var stored = minioService.getFilePathForTenant(tenantB, target).orElseThrow()) {
      assertArrayEquals(original, stored.readAllBytes(), "the existing object must be kept");
    }
  }

  @Test
  @DisplayName("given_typeSetWithoutTheDocumentType_should_notStoreTheObject")
  void given_typeSetWithoutTheDocumentType_should_notStoreTheObject() throws Exception {
    // Arrange: the same included document carrying its bytes as in the test above
    byte[] bytes = ("jsonapi-import-body-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    String target = DigestUtils.md5Hex(new ByteArrayInputStream(bytes)) + ".txt";
    ResourceObject includedDocument =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of("document_target", target),
            null);
    JsonApiDocument<ResourceObject> doc =
        new JsonApiDocument<>(null, List.of((Object) includedDocument));
    Map<String, byte[]> extras = Map.of(target, bytes);
    TenantContext.setCurrentTenant(tenantA);

    // Act: a type set that does not permit the type of the resource
    importer.handleImportDocument(
        doc, extras, tenantB, ImportTypes.only(Set.of(), Set.of("domains", "tags")));
    uploadedObjects.add(new String[] {tenantB, target});

    // Assert
    assertEquals(
        0,
        minioService.countObjects(tenantB + "/" + target),
        "no object may be stored for a resource whose type the import does not permit");
  }

  @Test
  @DisplayName("given_typeSetWithTheDocumentType_should_storeTheObject")
  void given_typeSetWithTheDocumentType_should_storeTheObject() throws Exception {
    // Arrange
    byte[] bytes = ("jsonapi-import-body-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    String target = DigestUtils.md5Hex(new ByteArrayInputStream(bytes)) + ".txt";
    ResourceObject includedDocument =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of("document_target", target),
            null);
    JsonApiDocument<ResourceObject> doc =
        new JsonApiDocument<>(null, List.of((Object) includedDocument));
    TenantContext.setCurrentTenant(tenantA);

    // Act: the production allowlist, which carries the document type as
    // resolveType(Document.class),
    // must let the document object through (a literal "document" would hide the singular/plural
    // mismatch between the wire type and the allowlist).
    importer.handleImportDocument(
        doc, Map.of(target, bytes), tenantB, ThreatArsenalImportService.CONTRACT_IMPORT);
    uploadedObjects.add(new String[] {tenantB, target});

    // Assert: the gate, not another condition, is what refused the object above
    assertEquals(1, minioService.countObjects(tenantB + "/" + target));
  }

  @Test
  @DisplayName(
      "given_relatedTagOfTheSameNameInAnotherTenantOfTheScope_should_createOneInTheWriteTenant")
  void given_relatedTagOfTheSameNameInAnotherTenantOfTheScope_should_createOneInTheWriteTenant() {
    // Arrange: tenant A holds a tag named like the one the bundle carries, and the import writes
    // into B with A on the ambient thread, inside a scope that holds both tenants.
    String tagName = "jsonapi-import-tag-" + UUID.randomUUID();
    Tag foreign = TagFixture.getTagWithText(tagName);
    foreign.setTenant(new Tenant(tenantA));
    tagRepository.save(foreign);
    entityManager.flush();
    entityManager.clear();
    String tagId = UUID.randomUUID().toString();
    String documentName = "jsonapi-import-doc-" + UUID.randomUUID();
    ResourceObject tag =
        new ResourceObject(
            tagId,
            resolveType(Tag.class),
            Map.of("tag_name", tagName, "tag_color", "#000000"),
            null);
    ResourceObject document =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of(
                "document_name",
                documentName,
                "document_type",
                "text/plain",
                "document_target",
                DigestUtils.md5Hex(documentName) + ".txt"),
            Map.of(
                "document_tags",
                new Relationship(List.of(new ResourceIdentifier(tagId, resolveType(Tag.class))))));
    TenantContext.setCurrentTenant(tenantA);

    // Act
    importer.handleImportEntity(
        new JsonApiDocument<>(document, List.of((Object) tag)),
        null,
        null,
        tenantB,
        ImportTypes.ANY);

    // Assert
    entityManager.flush();
    @SuppressWarnings("unchecked")
    List<String> tenants =
        entityManager
            .createNativeQuery("SELECT tenant_id FROM tags WHERE tag_name = ?1")
            .setParameter(1, tagName.toLowerCase())
            .getResultList();
    assertThat(tenants)
        .as("the bundle's tag is created in B, next to the tag of A")
        .containsExactlyInAnyOrder(tenantA, tenantB);
  }

  @Test
  @DisplayName("given_tagOfTheSameNameInTheWriteTenantAndAnother_should_reuseTheWriteTenantTag")
  void given_tagOfTheSameNameInTheWriteTenantAndAnother_should_reuseTheWriteTenantTag() {
    // Arrange: both tenants of the scope hold a tag named like the one the bundle carries, and the
    // other tenant's row is the first the business key finds.
    String tagName = "jsonapi-import-tag-" + UUID.randomUUID();
    Tag foreign = TagFixture.getTagWithText(tagName);
    foreign.setTenant(new Tenant(tenantA));
    tagRepository.save(foreign);
    Tag own = TagFixture.getTagWithText(tagName);
    own.setTenant(new Tenant(tenantB));
    String ownTagId = tagRepository.save(own).getId();
    entityManager.flush();
    entityManager.clear();
    String tagId = UUID.randomUUID().toString();
    String documentName = "jsonapi-import-doc-" + UUID.randomUUID();
    ResourceObject tag =
        new ResourceObject(
            tagId,
            resolveType(Tag.class),
            Map.of("tag_name", tagName, "tag_color", "#000000"),
            null);
    ResourceObject document =
        new ResourceObject(
            UUID.randomUUID().toString(),
            resolveType(Document.class),
            Map.of(
                "document_name",
                documentName,
                "document_type",
                "text/plain",
                "document_target",
                DigestUtils.md5Hex(documentName) + ".txt"),
            Map.of(
                "document_tags",
                new Relationship(List.of(new ResourceIdentifier(tagId, resolveType(Tag.class))))));
    TenantContext.setCurrentTenant(tenantA);

    // Act
    importer.handleImportEntity(
        new JsonApiDocument<>(document, List.of((Object) tag)),
        null,
        null,
        tenantB,
        ImportTypes.ANY);

    // Assert
    entityManager.flush();
    assertThat(
            entityManager
                .createNativeQuery("SELECT tenant_id FROM tags WHERE tag_name = ?1")
                .setParameter(1, tagName.toLowerCase())
                .getResultList())
        .as("the tag of the write tenant is reused: no copy is created")
        .containsExactlyInAnyOrder(tenantA, tenantB);
    assertThat(
            entityManager
                .createNativeQuery(
                    "SELECT dt.tag_id FROM documents_tags dt JOIN documents d ON d.document_id ="
                        + " dt.document_id WHERE d.document_name = ?1")
                .setParameter(1, documentName)
                .getResultList())
        .as("the document is linked to the tag of the write tenant")
        .containsExactly(ownTagId);
  }

  private String rowTenant(String documentName) {
    entityManager.flush();
    return (String)
        entityManager
            .createNativeQuery("SELECT tenant_id FROM documents WHERE document_name = ?1")
            .setParameter(1, documentName)
            .getSingleResult();
  }
}

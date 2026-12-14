package io.openaev.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.hash.FileFingerprint;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.stereotype.Component;

/** Steps the archive import tests share: build a scenario export, read rows in their tenant. */
@Component
class ScenarioArchiveTestSupport {

  /** A document node of the export, stored under the archive entry {@code entryKey}. */
  record ArchiveDocument(String id, String name, String entryKey) {}

  private final ObjectMapper mapper;
  private final EntityManager entityManager;
  private final TenantScopedTransaction tenantTx;

  ScenarioArchiveTestSupport(
      ObjectMapper mapper, EntityManager entityManager, TenantScopedTransaction tenantTx) {
    this.mapper = mapper;
    this.entityManager = entityManager;
    this.tenantTx = tenantTx;
  }

  /**
   * A scenario export named {@code scenarioName} with {@code documents}, and one archive entry per
   * key of {@code entryKeys}, each holding {@code content}. {@code extraNodes} adds the nodes that
   * reference the documents.
   */
  MockMultipartFile scenarioArchive(
      String scenarioName,
      List<ArchiveDocument> documents,
      List<String> entryKeys,
      String content,
      Consumer<ObjectNode> extraNodes)
      throws IOException {
    ObjectNode root = mapper.createObjectNode();
    root.put("export_version", 1);
    ObjectNode scenario = root.putObject("scenario_information");
    scenario.put("scenario_name", scenarioName);
    List.of("description", "subtitle", "category", "main_focus", "message_header", "message_footer")
        .forEach(field -> scenario.putNull("scenario_" + field));
    ArrayNode documentNodes = root.putArray("scenario_documents");
    for (ArchiveDocument document : documents) {
      ObjectNode node = documentNodes.addObject();
      node.put("document_id", document.id());
      node.put("document_name", document.name());
      node.putNull("document_description");
      node.put("document_target", document.entryKey());
      node.putArray("document_tags");
    }
    extraNodes.accept(root);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("scenario.json"));
      zip.write(mapper.writeValueAsBytes(root));
      zip.closeEntry();
      for (String entryKey : entryKeys) {
        zip.putNextEntry(new ZipEntry(entryKey));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }
    return new MockMultipartFile("file", "import.zip", "application/zip", bytes.toByteArray());
  }

  /** Runs {@code work} in {@code tenantId}, after the pending writes are flushed and cleared. */
  <T> T read(String tenantId, Supplier<T> work) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenantId), work::get);
  }

  /** The name the import stores a plain text entry holding {@code content} under. */
  static String contentName(String content) {
    return FileFingerprint.of(content.getBytes(StandardCharsets.UTF_8), "txt").storageName();
  }
}

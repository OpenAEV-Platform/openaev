package io.openaev.service;

import static io.openaev.utils.ExportFileNameUtils.META_ENTRY;
import static io.openaev.utils.ExportFileNameUtils.getDocumentEntryName;
import static io.openaev.utils.reflection.CollectionUtils.isCollection;
import static io.openaev.utils.reflection.CollectionUtils.toCollection;
import static io.openaev.utils.reflection.FieldUtils.getAllFields;
import static io.openaev.utils.reflection.FieldUtils.getField;
import static io.openaev.utils.reflection.RelationUtils.isRelation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.openaev.database.model.Base;
import io.openaev.database.model.Document;
import io.openaev.database.model.DualScopeBase;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.TenantBase;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.jsonapi.*;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.*;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import lombok.*;
import org.springframework.stereotype.Service;

/**
 * Service for exporting and importing entities as ZIP archives containing JSON API documents.
 *
 * <p>This service handles the serialization of entities with their related documents (files) into
 * ZIP archives for export, and the reverse process for import. The archive format includes:
 *
 * <ul>
 *   <li>A JSON API document ({@code <type>.json}) containing the entity and relationships
 *   <li>A metadata file ({@code meta.json}) with schema versioning information
 *   <li>Any associated document files referenced by the entity
 * </ul>
 *
 * <p>This is used for scenario/exercise import/export functionality.
 *
 * @param <T> the entity type being exported/imported
 * @see GenericJsonApiExporter
 * @see GenericJsonApiImporter
 */
@Service
@RequiredArgsConstructor
public class ZipJsonService<T extends Base> {

  @Resource private ObjectMapper mapper = new ObjectMapper();
  private final GenericJsonApiImporter<T> importer;
  private final GenericJsonApiExporter exporter;
  private final DocumentRepository documentRepository;
  private final FileService fileService;
  private final ImportArchiveReader archiveReader;

  /**
   * Exports an entity to a ZIP archive with all related documents.
   *
   * <p>This method scans the entity for Document relationships, retrieves their file content, and
   * packages everything into a ZIP archive along with the JSON API representation.
   *
   * @param entity the entity to export
   * @param extras additional files to include in the archive (may be null)
   * @param resource the JSON API document representation of the entity
   * @return the ZIP archive as a byte array
   * @throws IOException if writing the archive fails
   */
  public byte[] handleExportResource(
      T entity, Map<String, byte[]> extras, JsonApiDocument<ResourceObject> resource)
      throws IOException {
    if (extras == null) {
      extras = new HashMap<>();
    }
    String rootEntry = rootEntryName(resource);

    for (Field field : getAllFields(entity.getClass())) {
      if (!isRelation(field)) {
        continue;
      }

      Object value = getField(entity, field);
      if (value == null) {
        continue;
      }

      if (isCollection(field)) {
        Collection<?> col = toCollection(value);
        for (Object item : col) {
          if (item instanceof Document doc) {
            addDocumentToExtras(doc, extras, owningTenantId(entity), rootEntry);
          }
        }
      } else if (value instanceof Document doc) {
        addDocumentToExtras(doc, extras, owningTenantId(entity), rootEntry);
      }
    }
    // The file of a threat arsenal action belongs to its payload, one level down.
    if (entity instanceof InjectorContract contract && contract.getPayload() != null) {
      Optional<Document> payloadFile = contract.getPayload().getAttachedDocument();
      if (payloadFile.isPresent()) {
        addDocumentToExtras(payloadFile.get(), extras, owningTenantId(entity), rootEntry);
      }
    }

    return this.writeZip(resource, extras);
  }

  /**
   * The tenant the exported parent belongs to, or {@code null} for a platform-level parent with no
   * tenant. A document related to the parent is only bundled when it belongs to this tenant.
   */
  private static String owningTenantId(Base entity) {
    if (entity instanceof TenantBase tenantBase && tenantBase.getTenant() != null) {
      return tenantBase.getTenant().getId();
    }
    if (entity instanceof DualScopeBase dualScopeBase && dualScopeBase.getTenant() != null) {
      return dualScopeBase.getTenant().getId();
    }
    return null;
  }

  /**
   * Result of an import operation.
   *
   * @param jsonApiDocument JSON:API representation exported from the persisted entity
   * @param persistedData persisted root entity instance
   * @param sourceDocument the original JSON:API document as read from the imported file (before
   *     persistence); useful for reading legacy relationships that no longer exist on the entity
   */
  public record ImportOutput<T>(
      JsonApiDocument<ResourceObject> jsonApiDocument,
      T persistedData,
      JsonApiDocument<ResourceObject> sourceDocument) {}

  /**
   * Imports an entity from a ZIP archive.
   *
   * <p>This method parses the ZIP archive, extracts the JSON API document and associated files,
   * persists the entity, and returns the resulting document representation.
   *
   * @param fileBytes the ZIP archive content
   * @param nameAttributeKey the attribute key for the entity name (for suffix appending)
   * @param includeOptions options controlling which relationships to include
   * @param sanityCheck function to validate/modify the entity before persistence
   * @param suffix suffix to append to the entity name (e.g., " (copy)")
   * @return import output containing the exported JSON:API document and persisted entity
   * @throws IOException if reading the archive fails
   */
  public ImportOutput<T> handleImport(
      byte[] fileBytes,
      String nameAttributeKey,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String suffix,
      String writeTenantId)
      throws IOException {
    return handleImport(
        fileBytes,
        nameAttributeKey,
        includeOptions,
        sanityCheck,
        suffix,
        writeTenantId,
        ImportTypes.ANY);
  }

  /** Same import, restricted to the given resource types. */
  public ImportOutput<T> handleImport(
      byte[] fileBytes,
      String nameAttributeKey,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String suffix,
      String writeTenantId,
      ImportTypes types)
      throws IOException {
    return handleImport(
        new ByteArrayInputStream(fileBytes),
        nameAttributeKey,
        includeOptions,
        sanityCheck,
        suffix,
        writeTenantId,
        types);
  }

  /** Reads the archive from the stream, within the import limits. */
  public ImportOutput<T> handleImport(
      InputStream archive,
      String nameAttributeKey,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String suffix,
      String writeTenantId,
      ImportTypes types)
      throws IOException {
    ParsedZip parsed = this.readZip(archive);
    JsonApiDocument<ResourceObject> doc = parsed.getDocument();

    // Refuse an unsupported root before anything is written: handleImportDocument below uploads the
    // bundle's document files to object storage, which a later refusal in handleImportEntity would
    // not undo (object storage is not transactional).
    String rootType = doc.data() != null ? doc.data().type() : null;
    if (!types.allowsRoot(rootType)) {
      throw new IllegalArgumentException("Unsupported resource type for this import: " + rootType);
    }

    if (doc.data() != null && doc.data().attributes() != null) {
      Object current = doc.data().attributes().get(nameAttributeKey);
      if (current instanceof String s) {
        doc.data().attributes().put(nameAttributeKey, s + suffix);
      }
    }

    importer.handleImportDocument(doc, parsed.extras, writeTenantId, types);
    T persisted =
        importer.handleImportEntity(doc, includeOptions, sanityCheck, writeTenantId, types);

    return new ImportOutput<>(exporter.handleExport(persisted, includeOptions), persisted, doc);
  }

  /**
   * Returns the {@code data.type} of the JSON:API document of the archive, read by the same routine
   * as {@link #handleImport}, or {@code null} when the document has no data or no type.
   */
  public String readRootType(InputStream archive) throws IOException {
    JsonApiDocument<ResourceObject> doc = readRootDocument(archive);
    return doc != null && doc.data() != null ? doc.data().type() : null;
  }

  /**
   * Returns the root attribute {@code key} of the JSON:API document of the archive, read without
   * importing anything (for instance the name of a bundled dashboard), or {@code null} when the
   * document, its data or the attribute is absent.
   */
  public Object readRootAttribute(byte[] fileBytes, String key) throws IOException {
    JsonApiDocument<ResourceObject> doc = readRootDocument(new ByteArrayInputStream(fileBytes));
    if (doc == null || doc.data() == null || doc.data().attributes() == null) {
      return null;
    }
    return doc.data().attributes().get(key);
  }

  private JsonApiDocument<ResourceObject> readRootDocument(InputStream archive) throws IOException {
    // Read only the JSON:API document entries to resolve the root type, without materializing the
    // attachments: import dispatch reads the root type before handleImport parses the whole archive
    // again, and a full readZip here would decompress and buffer every attachment a second time.
    // The first JSON entry wins, exactly as readZip resolves the document handleImport imports, so
    // dispatch and import always agree on the root.
    ImportArchiveReader.Budget budget = archiveReader.newBudget();
    try (ZipInputStream zis = new ZipInputStream(archive)) {
      ZipEntry entry;
      while ((entry = zis.getNextEntry()) != null) {
        budget.countName(entry.getName());
        if (isDocumentEntry(entry)) {
          return mapper.readValue(
              budget.readEntry(zis),
              mapper
                  .getTypeFactory()
                  .constructParametricType(JsonApiDocument.class, ResourceObject.class));
        }
        budget.skipEntry(zis);
      }
    }
    return null;
  }

  private void addDocumentToExtras(
      Document doc, Map<String, byte[]> out, String owningTenantId, String rootEntry) {
    Document resolved =
        documentRepository.findById(doc.getId()).orElseThrow(IllegalArgumentException::new);

    Optional<InputStream> docStream = fileService.getFile(resolved, owningTenantId);
    if (docStream.isPresent()) {
      try {
        byte[] bytes = docStream.get().readAllBytes();
        out.put(getDocumentEntryName(resolved.getTarget(), rootEntry), bytes);
      } catch (IOException e) {
        throw new IllegalArgumentException("Failed to read file");
      }
    }
  }

  /**
   * Writes a JSON API document and extras to a ZIP archive.
   *
   * @param document the JSON API document to include
   * @param extras additional files to include, keyed by path
   * @return the ZIP archive as a byte array
   * @throws IOException if writing fails
   */
  public byte[] writeZip(JsonApiDocument<ResourceObject> document, Map<String, byte[]> extras)
      throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zos = new ZipOutputStream(bytes)) {
      String entryName = rootEntryName(document);

      // document.json
      zos.putNextEntry(new ZipEntry(entryName));
      ObjectWriter writer = mapper.writerWithDefaultPrettyPrinter();
      zos.write(writer.writeValueAsBytes(document));
      zos.closeEntry();

      // meta.json (schema versioning)
      Map<String, Object> meta = Map.of("schema", Map.of("kind", "jsonapi", "version", 1));
      zos.putNextEntry(new ZipEntry(META_ENTRY));
      zos.write(mapper.writeValueAsBytes(meta));
      zos.closeEntry();

      if (extras != null) {
        for (var e : extras.entrySet()) {
          if (e.getKey() == null || e.getKey().isBlank()) {
            continue;
          }
          zos.putNextEntry(new ZipEntry(e.getKey()));
          zos.write(e.getValue());
          zos.closeEntry();
        }
      }
    }
    return bytes.toByteArray();
  }

  /** The entry name of the JSON:API document of an archive: {@code <type>.json}. */
  private static String rootEntryName(JsonApiDocument<ResourceObject> document) {
    String rootType = document.data() != null ? document.data().type() : "document";
    return rootType + ".json";
  }

  private ParsedZip readZip(InputStream archive) throws IOException {
    JsonApiDocument<ResourceObject> doc = null;
    Map<String, byte[]> extras = new HashMap<>();
    ImportArchiveReader.Budget budget = archiveReader.newBudget();

    try (ZipInputStream zis = new ZipInputStream(archive)) {
      ZipEntry entry;
      while ((entry = zis.getNextEntry()) != null) {
        budget.countName(entry.getName());
        if (META_ENTRY.equals(entry.getName())) {
          budget.skipEntry(zis);
          continue;
        }
        byte[] content = budget.readEntry(zis);
        // The JSON:API document is the first JSON entry (writeZip writes it first): a later JSON
        // entry is a document file, such as a JSON payload attachment.
        if (doc == null && isDocumentEntry(entry)) {
          try {
            doc =
                mapper.readValue(
                    content,
                    mapper
                        .getTypeFactory()
                        .constructParametricType(JsonApiDocument.class, ResourceObject.class));
          } catch (Exception e) {
            throw new IllegalArgumentException(
                "Invalid JSONAPI document in ZIP: " + entry.getName(), e);
          }
        } else {
          extras.put(entry.getName(), content);
        }
        zis.closeEntry();
      }
    }

    if (doc == null) {
      throw new IllegalArgumentException("ZIP must contain a json file");
    }
    return new ParsedZip(doc, extras);
  }

  private static boolean isDocumentEntry(ZipEntry entry) {
    return entry.getName().endsWith(".json") && !META_ENTRY.equals(entry.getName());
  }

  /** Container for parsed ZIP archive contents. */
  @Getter
  @AllArgsConstructor
  @NoArgsConstructor(access = AccessLevel.PRIVATE)
  public static class ParsedZip {
    /** The JSON API document from the archive. */
    JsonApiDocument<ResourceObject> document;

    /** Additional files from the archive, keyed by path. */
    Map<String, byte[]> extras;
  }
}

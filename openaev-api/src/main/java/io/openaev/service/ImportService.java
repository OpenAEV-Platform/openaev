package io.openaev.service;

import static io.openaev.utils.ExportFileNameUtils.OBJECT_ENTRIES;
import static java.time.Instant.now;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.exception.ImportCapacityReachedException;
import io.openaev.importer.ImportException;
import io.openaev.importer.ImportResult;
import io.openaev.importer.Importer;
import io.openaev.importer.V1_DataImporter;
import io.openaev.utils.constants.Constants;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import lombok.RequiredArgsConstructor;
import net.lingala.zip4j.model.FileHeader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.reactive.function.UnsupportedMediaTypeException;

@Service
@RequiredArgsConstructor
public class ImportService {
  public static final String ZIP_PASSWORD = "infected";

  public static final String EXPORT_ENTRY_EXERCISE = "Exercise";
  public static final String EXPORT_ENTRY_SCENARIO = "Scenario";
  public static final String EXPORT_ENTRY_ATTACHMENT = "Attachment";
  public static final String STAGED_ARCHIVE_PREFIX = "openaev-import-";

  // Field prefixes of the exports the importer reads (simulation, scenario, inject, payload).
  private static final List<String> EXPORT_FIELD_PREFIXES =
      List.of("exercise_", "scenario_", "inject_", "payload_");

  private final Map<Integer, Importer> dataImporters = new HashMap<>();
  private final ImportArchiveReader archiveReader;
  private final ArchiveImportLimiter importLimiter;

  @Resource protected ObjectMapper mapper;

  @Autowired
  public void setV1_dataImporter(V1_DataImporter v1_dataImporter) {
    dataImporters.put(1, v1_dataImporter);
  }

  private ImportResult handleDataImport(
      TxCtx ctx,
      InputStream inputStream,
      Map<String, ImportEntry> docReferences,
      Exercise exercise,
      Scenario scenario,
      Asset asset,
      AssetGroup assetGroup,
      String suffix) {
    try {
      JsonNode importNode = mapper.readTree(inputStream);
      int importVersion = importNode.get("export_version").asInt();
      Importer importer = dataImporters.get(importVersion);
      if (importer != null) {
        return importer.importData(
            ctx, importNode, docReferences, exercise, scenario, asset, assetGroup, suffix);
      } else {
        throw new ImportException("Export with version " + importVersion + " is not supported");
      }
    } catch (Exception e) {
      throw new ImportException(e);
    }
  }

  // Kinds of archive entry the importer handles, told from the entry itself.
  enum EntryKind {
    // The exported exercise or scenario (the importer reads which one from the JSON).
    EXPORT,
    // A payload export archive: a nested zip carrying a payload.json, as payload exports wrote
    // before the JSON payload export.
    PAYLOAD_ARCHIVE,
    // Anything else: an attachment, looked up by its entry name.
    ATTACHMENT
  }

  // Tells the kind of an archive entry from its name and content, never from the zip entry
  // comment: standard zip tools drop entry comments, so an export unzipped and zipped again would
  // otherwise not import. A JSON object holding an export_version is the export, a nested zip
  // holding a payload.json is a payload archive, anything else is an attachment.
  static EntryKind inferEntryKind(
      String entryName,
      byte[] content,
      ObjectMapper objectMapper,
      ImportArchiveReader.Budget budget) {
    if (entryName.startsWith("__MACOSX/")) {
      return EntryKind.ATTACHMENT;
    }
    String lowerName = entryName.toLowerCase(Locale.ROOT);
    if (lowerName.endsWith(".json")) {
      try {
        JsonNode node = objectMapper.readTree(content);
        if (node != null && node.isObject() && node.has("export_version")) {
          return EntryKind.EXPORT;
        }
      } catch (IOException e) {
        // Not a JSON export file: keep it as an attachment.
      }
    } else if (lowerName.endsWith(".zip") && holdsPayloadJson(content, budget)) {
      return EntryKind.PAYLOAD_ARCHIVE;
    }
    return EntryKind.ATTACHMENT;
  }

  // A probe read, charged to the budget only when no payload.json is found: the extraction counts
  // the entries of an archive that holds one.
  private static boolean holdsPayloadJson(byte[] content, ImportArchiveReader.Budget budget) {
    ImportArchiveReader.Budget probe = budget.probe();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
      ZipEntry nested;
      while ((nested = zip.getNextEntry()) != null) {
        if ("payload.json".equals(nested.getName())) {
          return true;
        }
        probe.skipEntry(zip);
      }
    } catch (IOException e) {
      // Not a readable zip: an attachment.
    }
    budget.absorb(probe);
    return false;
  }

  // Names of the entries the exported objects reference as documents (document_target). Such an
  // entry is an attachment even when its content is itself an OpenAEV export or a payload archive.
  // Only the document fields the importer reads count: a document_target elsewhere, in an inject
  // content for example, names no entry. Only the lists of the exported objects count: an export
  // under a name the exporter gives its JSON, or one no export lists. An export listed as a
  // document under another name is an attachment, and its own list names no entry. When every
  // export is listed, the lists of all exports count.
  static Set<String> documentTargets(
      ZipFile zip, ObjectMapper objectMapper, ImportArchiveReader.Budget budget)
      throws IOException {
    Map<String, List<String>> targetsByExport = readTargetsByExport(zip, objectMapper, budget);
    Set<String> listed = new HashSet<>();
    targetsByExport.values().forEach(listed::addAll);
    List<List<String>> exportedObjectTargets =
        targetsByExport.entrySet().stream()
            .filter(
                export ->
                    OBJECT_ENTRIES.contains(export.getKey()) || !listed.contains(export.getKey()))
            .map(Map.Entry::getValue)
            .toList();
    if (exportedObjectTargets.isEmpty()) {
      return listed;
    }
    Set<String> targets = new HashSet<>();
    exportedObjectTargets.forEach(targets::addAll);
    return targets;
  }

  private static Map<String, List<String>> readTargetsByExport(
      ZipFile zip, ObjectMapper objectMapper, ImportArchiveReader.Budget budget)
      throws IOException {
    Map<String, List<String>> targetsByExport = new HashMap<>();
    Enumeration<? extends ZipEntry> entries = zip.entries();
    while (entries.hasMoreElements()) {
      ZipEntry entry = entries.nextElement();
      String entryName = entry.getName();
      if (entry.isDirectory() || !entryName.toLowerCase(Locale.ROOT).endsWith(".json")) {
        continue;
      }
      byte[] content;
      try (InputStream entryStream = zip.getInputStream(entry)) {
        content = budget.readEntry(entryStream);
      }
      if (inferEntryKind(entryName, content, objectMapper, budget) == EntryKind.EXPORT) {
        targetsByExport.put(entryName, listedDocumentTargets(objectMapper.readTree(content)));
      }
    }
    return targetsByExport;
  }

  // Targets of the documents listed in <prefix>documents, <prefix>arguments_documents and
  // <prefix>document of an export.
  private static List<String> listedDocumentTargets(JsonNode export) {
    List<JsonNode> documents = new ArrayList<>();
    for (String prefix : EXPORT_FIELD_PREFIXES) {
      export.path(prefix + "documents").forEach(documents::add);
      export.path(prefix + "arguments_documents").forEach(documents::add);
      documents.add(export.path(prefix + "document"));
    }
    return documents.stream()
        .map(document -> document.path("document_target"))
        .filter(JsonNode::isTextual)
        .map(JsonNode::textValue)
        .toList();
  }

  /**
   * Takes an archive import slot, held until the transaction ends.
   *
   * @throws ImportArchiveLimitException when the file is larger than the archive file size, before
   *     a slot is taken
   * @throws ImportCapacityReachedException at once when every archive import slot is taken
   */
  @Transactional(rollbackFor = Exception.class)
  public ImportResult handleFileImport(
      TxCtx ctx, MultipartFile file, Exercise exercise, Scenario scenario) throws Exception {
    importLimiter.admitUpload(file.getSize());
    return handleInputStreamImport(
        ctx,
        file.getInputStream(),
        exercise,
        scenario,
        null,
        null,
        Constants.IMPORTED_OBJECT_NAME_SUFFIX);
  }

  /**
   * Imports an archive of the platform or the catalogue: takes no archive import slot. A refusal on
   * a limit comes before any write and leaves the transaction of the caller as it is.
   */
  @Transactional(rollbackFor = Exception.class, noRollbackFor = ImportArchiveLimitException.class)
  public ImportResult handleInputStreamFileImport(
      TxCtx ctx,
      InputStream is,
      Exercise exercise,
      Scenario scenario,
      Asset asset,
      AssetGroup assetGroup,
      String suffix)
      throws Exception {
    return handleInputStreamImport(ctx, is, exercise, scenario, asset, assetGroup, suffix);
  }

  private ImportResult handleInputStreamImport(
      TxCtx ctx,
      InputStream is,
      Exercise exercise,
      Scenario scenario,
      Asset asset,
      AssetGroup assetGroup,
      String suffix)
      throws Exception {
    File tempFile = createStagingFile(is);
    try (ZipFile parentZip = archiveReader.openArchive(is, tempFile)) { // java.util.zip.ZipFile!
      List<InputStream> dataImports = new ArrayList<>();
      Map<String, ImportEntry> docReferences = new HashMap<>();
      // A budget of its own: the loop below reads these entries again.
      Set<String> documentTargets = documentTargets(parentZip, mapper, archiveReader.newBudget());
      ImportArchiveReader.Budget budget = archiveReader.newBudget();
      Enumeration<? extends ZipEntry> entries = parentZip.entries();
      Set<String> attachmentArchives = new HashSet<>();

      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        boolean directImport = false;
        String entryName = entry.getName();
        byte[] encryptedAttachmentsBuffer = null;
        byte[] encryptedArgumentsAttachmentsBuffer = null;
        if (entry.isDirectory()) {
          try (InputStream directoryStream = parentZip.getInputStream(entry)) {
            budget.skipEntry(directoryStream);
          }
          continue;
        }
        // Handle direct import of payloads
        if (entryName.contains("payload.json")) {
          try (InputStream dataStream = parentZip.getInputStream(entry)) {
            dataImports.add(new ByteArrayInputStream(budget.readEntry(dataStream)));
            directImport = true;
          }
        } else if (entryName.contains("attachments.zip")) {
          refuseRepeatedName(attachmentArchives, entryName);
          try (InputStream dataStream = parentZip.getInputStream(entry)) {
            encryptedAttachmentsBuffer = budget.readEntry(dataStream);
            directImport = true;
          }
        }

        if (!directImport) {
          // Every other entry is typed from its name and content; a document the export references
          // stays an attachment whatever it holds.
          byte[] content;
          try (InputStream entryStream = parentZip.getInputStream(entry)) {
            content = budget.readEntry(entryStream);
          }
          EntryKind kind =
              documentTargets.contains(entryName)
                  ? EntryKind.ATTACHMENT
                  : inferEntryKind(entryName, content, mapper, budget);
          if (kind == EntryKind.PAYLOAD_ARCHIVE) {
            Set<String> nestedAttachmentArchives = new HashSet<>();
            try (ZipInputStream payloadZipInputStream =
                new ZipInputStream(new ByteArrayInputStream(content))) {
              ZipEntry payloadEntry;
              while ((payloadEntry = payloadZipInputStream.getNextEntry()) != null) {
                String payloadEntryName = payloadEntry.getName();
                if ("payload.json".equals(payloadEntryName)) {
                  dataImports.add(
                      new ByteArrayInputStream(budget.readEntry(payloadZipInputStream)));
                } else if ("attachments.zip".equals(payloadEntryName)) {
                  refuseRepeatedName(nestedAttachmentArchives, payloadEntryName);
                  encryptedAttachmentsBuffer = budget.readEntry(payloadZipInputStream);
                } else if ("arguments_attachments.zip".equals(payloadEntryName)) {
                  refuseRepeatedName(nestedAttachmentArchives, payloadEntryName);
                  encryptedArgumentsAttachmentsBuffer = budget.readEntry(payloadZipInputStream);
                } else {
                  budget.skipEntry(payloadZipInputStream);
                }
                payloadZipInputStream.closeEntry();
              }
            }
          } else if (kind == EntryKind.EXPORT) {
            dataImports.add(new ByteArrayInputStream(content));
          } else {
            docReferences.put(
                entryName,
                new ImportEntry(entry, new ByteArrayInputStream(content), content.length));
          }
        }

        if (encryptedAttachmentsBuffer != null) {
          readEncryptedAttachments(encryptedAttachmentsBuffer, budget, docReferences);
        }
        if (encryptedArgumentsAttachmentsBuffer != null) {
          readEncryptedAttachments(encryptedArgumentsAttachmentsBuffer, budget, docReferences);
        }
      }

      if (dataImports.isEmpty()) {
        throw new UnsupportedMediaTypeException(
            "Import file is using an incorrect format (no exercise, scenario or payload found)");
      }

      // Process all loaded data. A single ZIP can carry the main Exercise/Scenario file plus one or
      // more payload.json (direct-import or nested in a PayloadArchive): aggregate the missing
      // actions reported by every importData call into one consolidated result.
      ImportResult aggregated = ImportResult.empty();
      for (InputStream dataStream : dataImports) {
        aggregated =
            aggregated.and(
                handleDataImport(
                    ctx, dataStream, docReferences, exercise, scenario, asset, assetGroup, suffix));
      }
      return aggregated;
    } finally {
      tempFile.delete();
    }
  }

  /** Closes the archive when the staging file cannot be created, and throws that failure. */
  private File createStagingFile(InputStream archive) throws IOException {
    try {
      return archiveReader.createStaging(STAGED_ARCHIVE_PREFIX + now().getEpochSecond());
    } catch (IOException | RuntimeException failure) {
      archiveReader.closeAfterFailure(archive, failure);
      throw failure;
    }
  }

  /**
   * @throws ImportArchiveLimitException when {@code names} holds the name: a zip can repeat one
   */
  private static void refuseRepeatedName(Set<String> names, String entryName) {
    if (!names.add(entryName)) {
      throw new ImportArchiveLimitException(
          "The archive holds more than one entry named " + entryName);
    }
  }

  // zip4j builds the header of every entry when it opens the file: they are bounded first.
  private void readEncryptedAttachments(
      byte[] archive, ImportArchiveReader.Budget budget, Map<String, ImportEntry> docReferences)
      throws IOException {
    archiveReader.checkDirectoryRecords(archive);
    File staging = archiveReader.createStaging(STAGED_ARCHIVE_PREFIX);
    try {
      Files.write(staging.toPath(), archive);
      try (net.lingala.zip4j.ZipFile encryptedZip =
          new net.lingala.zip4j.ZipFile(staging, ZIP_PASSWORD.toCharArray())) {
        for (FileHeader header : encryptedZip.getFileHeaders()) {
          try (InputStream entry = encryptedZip.getInputStream(header)) {
            String filename = header.getFileName();
            byte[] fileBytes = budget.readEntry(entry);
            docReferences.put(
                filename,
                new ImportEntry(
                    new ZipEntry(filename), new ByteArrayInputStream(fileBytes), fileBytes.length));
          }
        }
      }
    } finally {
      staging.delete();
    }
  }
}

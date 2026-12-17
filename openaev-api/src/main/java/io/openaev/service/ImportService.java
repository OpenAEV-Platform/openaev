package io.openaev.service;

import static io.openaev.utils.ExportFileNameUtils.OBJECT_ENTRIES;
import static java.io.File.createTempFile;
import static java.time.Instant.now;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.importer.ImportException;
import io.openaev.importer.ImportResult;
import io.openaev.importer.Importer;
import io.openaev.importer.V1_DataImporter;
import io.openaev.utils.constants.Constants;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.reactive.function.UnsupportedMediaTypeException;

@Service
public class ImportService {
  public static final String ZIP_PASSWORD = "infected";

  public static final String EXPORT_ENTRY_EXERCISE = "Exercise";
  public static final String EXPORT_ENTRY_SCENARIO = "Scenario";
  public static final String EXPORT_ENTRY_ATTACHMENT = "Attachment";

  // Field prefixes of the exports the importer reads (simulation, scenario, inject, payload).
  private static final List<String> EXPORT_FIELD_PREFIXES =
      List.of("exercise_", "scenario_", "inject_", "payload_");

  private final Map<Integer, Importer> dataImporters = new HashMap<>();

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
  static EntryKind inferEntryKind(String entryName, byte[] content, ObjectMapper objectMapper) {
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
    } else if (lowerName.endsWith(".zip") && holdsPayloadJson(content)) {
      return EntryKind.PAYLOAD_ARCHIVE;
    }
    return EntryKind.ATTACHMENT;
  }

  private static boolean holdsPayloadJson(byte[] content) {
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
      ZipEntry nested;
      while ((nested = zip.getNextEntry()) != null) {
        if ("payload.json".equals(nested.getName())) {
          return true;
        }
      }
    } catch (IOException e) {
      // Not a readable zip: an attachment.
    }
    return false;
  }

  // Names of the entries the exported objects reference as documents (document_target). Such an
  // entry is an attachment even when its content is itself an OpenAEV export or a payload archive.
  // Only the document fields the importer reads count: a document_target elsewhere, in an inject
  // content for example, names no entry. Only the lists of the exported objects count: an export
  // under a name the exporter gives its JSON, or one no export lists. An export listed as a
  // document under another name is an attachment, and its own list names no entry. When every
  // export is listed, the lists of all exports count.
  static Set<String> documentTargets(ZipFile zip, ObjectMapper objectMapper) throws IOException {
    Map<String, List<String>> targetsByExport = readTargetsByExport(zip, objectMapper);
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
      ZipFile zip, ObjectMapper objectMapper) throws IOException {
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
        content = IOUtils.toByteArray(entryStream);
      }
      if (inferEntryKind(entryName, content, objectMapper) == EntryKind.EXPORT) {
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

  @Transactional(rollbackFor = Exception.class)
  public ImportResult handleFileImport(
      TxCtx ctx, MultipartFile file, Exercise exercise, Scenario scenario) throws Exception {
    return handleInputStreamImport(
        ctx,
        file.getInputStream(),
        exercise,
        scenario,
        null,
        null,
        Constants.IMPORTED_OBJECT_NAME_SUFFIX);
  }

  @Transactional(rollbackFor = Exception.class)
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
    File tempFile = createTempFile("openaev-import-" + now().getEpochSecond(), ".zip");
    FileUtils.copyInputStreamToFile(is, tempFile);
    is.close();

    try (ZipFile parentZip = new ZipFile(tempFile)) { // java.util.zip.ZipFile!
      List<InputStream> dataImports = new ArrayList<>();
      Map<String, ImportEntry> docReferences = new HashMap<>();
      Set<String> documentTargets = documentTargets(parentZip, mapper);
      Enumeration<? extends ZipEntry> entries = parentZip.entries();

      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        boolean directImport = false;
        String entryName = entry.getName();
        ByteArrayOutputStream encryptedAttachmentsBuffer = null;
        ByteArrayOutputStream encryptedArgumentsAttachmentsBuffer = null;
        if (entry.isDirectory()) {
          continue;
        }
        // Handle direct import of payloads
        if (entryName.contains("payload.json")) {
          try (InputStream dataStream = parentZip.getInputStream(entry)) {
            ByteArrayOutputStream jsonBuffer = new ByteArrayOutputStream();
            IOUtils.copy(dataStream, jsonBuffer);
            dataImports.add(new ByteArrayInputStream(jsonBuffer.toByteArray()));
            directImport = true;
          }
        } else if (entryName.contains("attachments.zip")) {
          try (InputStream dataStream = parentZip.getInputStream(entry)) {
            encryptedAttachmentsBuffer = new ByteArrayOutputStream();
            IOUtils.copy(dataStream, encryptedAttachmentsBuffer);
            directImport = true;
          }
        } else if (entryName.contains("arguments_attachments.zip")) {
          try (InputStream dataStream = parentZip.getInputStream(entry)) {
            encryptedArgumentsAttachmentsBuffer = new ByteArrayOutputStream();
            IOUtils.copy(dataStream, encryptedArgumentsAttachmentsBuffer);
            directImport = true;
          }
        }

        if (!directImport) {
          // Every other entry is typed from its name and content; a document the export references
          // stays an attachment whatever it holds.
          byte[] content;
          try (InputStream entryStream = parentZip.getInputStream(entry)) {
            content = IOUtils.toByteArray(entryStream);
          }
          EntryKind kind =
              documentTargets.contains(entryName)
                  ? EntryKind.ATTACHMENT
                  : inferEntryKind(entryName, content, mapper);
          if (kind == EntryKind.PAYLOAD_ARCHIVE) {
            try (ZipInputStream payloadZipInputStream =
                new ZipInputStream(new ByteArrayInputStream(content))) {
              ZipEntry payloadEntry;
              while ((payloadEntry = payloadZipInputStream.getNextEntry()) != null) {
                String payloadEntryName = payloadEntry.getName();
                if ("payload.json".equals(payloadEntryName)) {
                  ByteArrayOutputStream jsonBuffer = new ByteArrayOutputStream();
                  IOUtils.copy(payloadZipInputStream, jsonBuffer);
                  dataImports.add(new ByteArrayInputStream(jsonBuffer.toByteArray()));
                } else if ("attachments.zip".equals(payloadEntryName)) {
                  encryptedAttachmentsBuffer = new ByteArrayOutputStream();
                  IOUtils.copy(payloadZipInputStream, encryptedAttachmentsBuffer);
                } else if ("arguments_attachments.zip".equals(payloadEntryName)) {
                  encryptedArgumentsAttachmentsBuffer = new ByteArrayOutputStream();
                  IOUtils.copy(payloadZipInputStream, encryptedArgumentsAttachmentsBuffer);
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

        // If encrypted attachments exist, extract with zip4j
        if (encryptedAttachmentsBuffer != null) {
          File tempEncryptedAttachmentFile = createTempFile("encrypted-attachment", ".zip");
          try {
            FileUtils.writeByteArrayToFile(
                tempEncryptedAttachmentFile, encryptedAttachmentsBuffer.toByteArray());
            try (net.lingala.zip4j.ZipFile encryptedZip =
                new net.lingala.zip4j.ZipFile(
                    tempEncryptedAttachmentFile, ZIP_PASSWORD.toCharArray())) {
              encryptedZip.setRunInThread(false);
              for (net.lingala.zip4j.model.FileHeader encHeader : encryptedZip.getFileHeaders()) {
                try (InputStream fileInZip = encryptedZip.getInputStream(encHeader)) {
                  String filename = encHeader.getFileName();
                  byte[] fileBytes = IOUtils.toByteArray(fileInZip);
                  ZipEntry fakeEntry = new ZipEntry(filename);
                  docReferences.put(
                      filename,
                      new ImportEntry(
                          fakeEntry, new ByteArrayInputStream(fileBytes), fileBytes.length));
                }
              }
            }
          } finally {
            tempEncryptedAttachmentFile.delete();
          }
        }
        // If encrypted arguments attachments exist, extract with zip4j
        if (encryptedArgumentsAttachmentsBuffer != null) {
          File tempEncryptedAttachmentFile = createTempFile("encrypted-attachment", ".zip");
          try {
            FileUtils.writeByteArrayToFile(
                tempEncryptedAttachmentFile, encryptedArgumentsAttachmentsBuffer.toByteArray());
            try (net.lingala.zip4j.ZipFile encryptedZip =
                new net.lingala.zip4j.ZipFile(
                    tempEncryptedAttachmentFile, ZIP_PASSWORD.toCharArray())) {
              encryptedZip.setRunInThread(false);
              for (net.lingala.zip4j.model.FileHeader encHeader : encryptedZip.getFileHeaders()) {
                try (InputStream fileInZip = encryptedZip.getInputStream(encHeader)) {
                  String filename = encHeader.getFileName();
                  byte[] fileBytes = IOUtils.toByteArray(fileInZip);
                  ZipEntry fakeEntry = new ZipEntry(filename);
                  docReferences.put(
                      filename,
                      new ImportEntry(
                          fakeEntry, new ByteArrayInputStream(fileBytes), fileBytes.length));
                }
              }
            }
          } finally {
            tempEncryptedAttachmentFile.delete();
          }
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
}

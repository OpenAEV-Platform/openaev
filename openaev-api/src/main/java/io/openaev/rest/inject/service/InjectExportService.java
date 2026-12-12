package io.openaev.rest.inject.service;

import static io.openaev.service.ImportService.EXPORT_ENTRY_ATTACHMENT;
import static io.openaev.service.ImportService.EXPORT_ENTRY_EXERCISE;
import static io.openaev.utils.ExportFileNameUtils.INJECTS_ENTRY;
import static io.openaev.utils.ExportFileNameUtils.buildDocumentEntryNames;
import static io.openaev.utils.ExportFileNameUtils.rewriteDocumentTargets;
import static java.time.Instant.now;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.Document;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.export.FileExportBase;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.exports.ExportOptions;
import io.openaev.rest.inject.exports.InjectsFileExport;
import io.openaev.service.ArticleService;
import io.openaev.service.ChallengeService;
import io.openaev.service.FileService;
import io.openaev.service.organization.OrganizationService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class InjectExportService {
  @Resource protected ObjectMapper mapper;
  @Resource private DocumentRepository documentRepository;
  @Resource private ChallengeService challengeService;
  @Resource private ArticleService articleService;
  @Resource private FileService fileService;
  @Resource private OrganizationService organizationService;

  public String getZipFileName(int exportOptionsMask) {
    String infos =
        "("
            + (ExportOptions.has(ExportOptions.WITH_TEAMS, exportOptionsMask)
                ? "with_teams"
                : "no_teams")
            + " & "
            + (ExportOptions.has(ExportOptions.WITH_PLAYERS, exportOptionsMask)
                ? "with_players"
                : "no_players")
            + " & "
            + (ExportOptions.has(ExportOptions.WITH_VARIABLE_VALUES, exportOptionsMask)
                ? "with_variable_values"
                : "no_variable_values")
            + ")";
    return ("injects_" + now().toString()) + "_" + infos + ".zip";
  }

  public byte[] exportInjectsToZip(List<Inject> injects, int exportOptionsMask) throws IOException {
    ObjectMapper objectMapper = mapper.copy();

    InjectsFileExport importExport =
        InjectsFileExport.fromInjects(
                injects,
                objectMapper,
                this.challengeService,
                this.articleService,
                this.organizationService)
            .withOptions(exportOptionsMask);

    List<Document> documents =
        importExport.getAllDocumentIds().stream()
            .distinct()
            .map(
                docId ->
                    documentRepository.findById(docId).orElseThrow(ElementNotFoundException::new))
            .toList();
    Map<String, String> entryNames =
        buildDocumentEntryNames(documents.stream().map(Document::getTarget).toList());

    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    ZipOutputStream zipExport = new ZipOutputStream(outputStream);
    ZipEntry zipEntry = new ZipEntry(INJECTS_ENTRY);
    zipEntry.setComment(EXPORT_ENTRY_EXERCISE);
    zipExport.putNextEntry(zipEntry);
    ObjectNode exportNode = importExport.getObjectMapper().valueToTree(importExport);
    FileExportBase.dropForeignOrganizationReferences(exportNode, "inject");
    rewriteDocumentTargets(exportNode, "inject_documents", entryNames);
    zipExport.write(
        importExport
            .getObjectMapper()
            .writerWithDefaultPrettyPrinter()
            .writeValueAsBytes(exportNode));
    zipExport.closeEntry();
    // The injects of one export belong to a single exercise or scenario, hence a single tenant. A
    // set spanning tenants is only reachable by crafting a cross-tenant selection on the header
    // route; picking the first inject's tenant would silently drop the other tenants' attachments
    // while leaving their ids in the JSON, producing a corrupt archive. Refuse it explicitly.
    Set<String> injectTenantIds =
        injects.stream()
            .map(Inject::getTenant)
            .filter(tenant -> tenant != null && tenant.getId() != null)
            .map(Tenant::getId)
            .collect(Collectors.toSet());
    if (injectTenantIds.size() > 1) {
      throw new BadRequestException("Cannot export injects that span multiple tenants.");
    }
    String owningTenantId = injectTenantIds.stream().findFirst().orElse(null);
    // Add the actual files for the documents
    documents.forEach(
        doc -> {
          Optional<InputStream> docStream = fileService.getFile(doc, owningTenantId);
          if (docStream.isPresent()) {
            try {
              ZipEntry zipDoc = new ZipEntry(entryNames.get(doc.getTarget()));
              zipDoc.setComment(EXPORT_ENTRY_ATTACHMENT);
              byte[] data = docStream.get().readAllBytes();
              zipExport.putNextEntry(zipDoc);
              zipExport.write(data);
              zipExport.closeEntry();
            } catch (IOException e) {
              log.error(e.getMessage(), e);
            }
          }
        });
    zipExport.finish();
    zipExport.close();

    return outputStream.toByteArray();
  }
}

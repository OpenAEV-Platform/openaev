package io.openaev.jsonapi;

import static java.time.format.DateTimeFormatter.ofPattern;

import io.openaev.database.model.Base;
import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.exception.ImportCapacityReachedException;
import io.openaev.service.ArchiveImportLimiter;
import io.openaev.service.ImportArchiveReader;
import io.openaev.service.ZipJsonService;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.function.Function;
import lombok.*;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
@RequiredArgsConstructor
public class ZipJsonApi<T extends Base> {

  public static final DateTimeFormatter FORMATTER = ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

  private static final String IMPORTED_OBJECT_NAME_SUFFIX = " (Import)";

  private final GenericJsonApiExporter exporter;
  private final ZipJsonService<T> zipJsonService;
  private final ArchiveImportLimiter importLimiter;
  private final ImportArchiveReader archiveReader;

  // -- EXPORT --

  public ResponseEntity<byte[]> handleExport(T entity) throws IOException {
    return handleExport(entity, null, null);
  }

  public ResponseEntity<byte[]> handleExport(
      T entity, Map<String, byte[]> extras, IncludeOptions includeOptions) throws IOException {
    return handleExport(entity, extras, includeOptions, null);
  }

  /**
   * Exports the entity as a ZIP, optionally overriding the download filename prefix. The JSON:API
   * document type stays untouched (import compatibility); only the user-facing filename changes.
   *
   * @param filenamePrefix the filename prefix, or null to default to the JSON:API resource type
   */
  public ResponseEntity<byte[]> handleExport(
      T entity, Map<String, byte[]> extras, IncludeOptions includeOptions, String filenamePrefix)
      throws IOException {

    JsonApiDocument<ResourceObject> resource = exporter.handleExport(entity, includeOptions);
    byte[] zipBytes = this.zipJsonService.handleExportResource(entity, extras, resource);

    String prefix = filenamePrefix != null ? filenamePrefix : resource.data().type();
    String filename =
        prefix + "-" + entity.getId() + "-" + ZonedDateTime.now().format(FORMATTER) + ".zip";

    HttpHeaders headers = new HttpHeaders();
    headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());

    return ResponseEntity.ok()
        .headers(headers)
        .contentLength(zipBytes.length)
        .contentType(MediaType.parseMediaType("application/zip"))
        .body(zipBytes);
  }

  // -- IMPORT --

  /**
   * The root type of the document that {@code handleImport} would import from this file. Takes an
   * archive import slot, held until the transaction ends.
   *
   * @throws ImportArchiveLimitException when the file is larger than the archive file size, before
   *     a slot is taken
   * @throws ImportCapacityReachedException at once when every archive import slot is taken
   */
  public String readRootType(MultipartFile file) throws IOException {
    admitImport(file);
    return this.zipJsonService.readRootType(file.getInputStream());
  }

  /**
   * Takes an archive import slot, held until the transaction ends.
   *
   * @throws ImportArchiveLimitException when the file is larger than the archive file size, before
   *     a slot is taken
   * @throws ImportCapacityReachedException at once when every archive import slot is taken
   */
  public ZipJsonService.ImportOutput<T> handleImport(
      MultipartFile file,
      String nameAttributeKey,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String writeTenantId)
      throws IOException {
    return handleImport(
        file, nameAttributeKey, includeOptions, sanityCheck, writeTenantId, ImportTypes.ANY);
  }

  /**
   * Same import, restricted to the given resource types; it checks the same size and takes the same
   * slot.
   *
   * @throws ImportArchiveLimitException when the file is larger than the archive file size, before
   *     a slot is taken
   * @throws ImportCapacityReachedException at once when every archive import slot is taken
   */
  public ZipJsonService.ImportOutput<T> handleImport(
      MultipartFile file,
      String nameAttributeKey,
      IncludeOptions includeOptions,
      Function<T, T> sanityCheck,
      String writeTenantId,
      ImportTypes types)
      throws IOException {
    admitImport(file);
    return this.zipJsonService.handleImport(
        file.getInputStream(),
        nameAttributeKey,
        includeOptions,
        sanityCheck,
        IMPORTED_OBJECT_NAME_SUFFIX,
        writeTenantId,
        types);
  }

  private void admitImport(MultipartFile file) {
    archiveReader.checkArchiveSize(file.getSize());
    importLimiter.admitImport();
  }
}

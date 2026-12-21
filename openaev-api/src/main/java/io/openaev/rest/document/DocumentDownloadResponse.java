package io.openaev.rest.document;

import io.openaev.database.model.Document;
import java.io.InputStream;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

public final class DocumentDownloadResponse {

  private DocumentDownloadResponse() {}

  public static ResponseEntity<InputStreamResource> of(Document document, InputStream file) {
    return ResponseEntity.ok()
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=" + DocumentService.encodeFileName(document.getName()))
        .header(HttpHeaders.CONTENT_TYPE, document.getType())
        .body(new InputStreamResource(file));
  }
}

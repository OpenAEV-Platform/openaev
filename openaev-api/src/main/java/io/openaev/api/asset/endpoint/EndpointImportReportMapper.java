package io.openaev.api.asset.endpoint;

import io.openaev.api.asset.endpoint.dto.EndpointImportReport;
import io.openaev.api.import_report.ImportReportMapper;
import io.openaev.service.endpoint_import.EndpointCsvImportService.EndpointImportResult;
import io.openaev.service.import_report.ImportResultRow;

public final class EndpointImportReportMapper {

  private EndpointImportReportMapper() {}

  public static EndpointImportReport toReport(EndpointImportResult result) {
    return new EndpointImportReport(
        ImportReportMapper.toReport(result.endpoints()),
        result.createdMarkings().stream().map(ImportResultRow::values).toList());
  }
}

package io.openaev.api.asset.endpoint;

import static io.openaev.service.marking_definition.MarkingCsvParser.COLUMN_COLOR;
import static io.openaev.service.marking_definition.MarkingCsvParser.COLUMN_DEFINITION;
import static io.openaev.service.marking_definition.MarkingCsvParser.COLUMN_ORDER;
import static io.openaev.service.marking_definition.MarkingCsvParser.COLUMN_TYPE;

import io.openaev.api.asset.endpoint.dto.EndpointImportReport;
import io.openaev.api.import_report.ImportReportMapper;
import io.openaev.api.marking_definition.dto.MarkingDefinitionSimple;
import io.openaev.service.endpoint_import.EndpointCsvImportService.EndpointImportResult;
import io.openaev.service.import_report.ImportResultRow;
import java.util.Map;

public final class EndpointImportReportMapper {

  private EndpointImportReportMapper() {}

  public static EndpointImportReport toReport(EndpointImportResult result) {
    return new EndpointImportReport(
        ImportReportMapper.toReport(result.endpoints()),
        result.createdMarkings().stream()
            .map(ImportResultRow::values)
            .map(EndpointImportReportMapper::toMarking)
            .toList());
  }

  // A created row passed the batch's checks, so its order holds an int.
  private static MarkingDefinitionSimple toMarking(Map<String, String> values) {
    return new MarkingDefinitionSimple(
        values.get(COLUMN_TYPE),
        values.get(COLUMN_DEFINITION),
        values.get(COLUMN_COLOR),
        Integer.valueOf(values.get(COLUMN_ORDER)));
  }
}

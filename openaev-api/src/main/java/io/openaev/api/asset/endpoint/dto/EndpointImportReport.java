package io.openaev.api.asset.endpoint.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.api.import_report.dto.ImportReport;
import io.openaev.api.marking_definition.form.MarkingDefinitionOutput;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * @param report one row per endpoint of the file
 * @param createdMarkings the markings created for the imported endpoints
 */
public record EndpointImportReport(
    @JsonProperty("endpoint_import_report") @NotNull ImportReport report,
    @JsonProperty("endpoint_import_created_markings") @NotNull
        List<MarkingDefinitionOutput> createdMarkings) {}

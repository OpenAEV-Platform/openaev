package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.FindingStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** What the ingest or the withdrawal did with one external finding (#10469). */
public record ExternalFindingResult(
    @JsonProperty("external_id") String externalId,
    @Schema(description = "The finding it is recorded on, one per asset and CVE")
        @JsonProperty("finding_id")
        String findingId,
    @JsonProperty("finding_occurrence_id") String occurrenceId,
    @JsonProperty("asset_id") String assetId,
    @Schema(description = "created, unchanged, reopened, rejected, closed or not_found")
        @JsonProperty("outcome")
        String outcome,
    @JsonProperty("finding_status") FindingStatus status) {}

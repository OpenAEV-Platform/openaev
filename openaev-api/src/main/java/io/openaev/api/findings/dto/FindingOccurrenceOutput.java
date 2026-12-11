package io.openaev.api.findings.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.FindingObservation;
import io.openaev.rest.inject.output.InjectSimple;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Builder;

@Builder
public record FindingOccurrenceOutput(
    @JsonProperty("finding_occurrence_id") @NotBlank String id,
    @JsonProperty("finding_occurrence_date") @NotNull Instant date,
    @JsonProperty("finding_occurrence_field") String field,
    @Schema(description = "Null once the inject is deleted or its simulation reset")
        @JsonProperty("finding_occurrence_inject")
        InjectSimple inject,
    @JsonProperty("finding_occurrence_simulation") FindingOccurrenceContext simulation,
    @JsonProperty("finding_occurrence_scenario") FindingOccurrenceContext scenario,
    @Schema(description = "ACTIVE when an inject observed it, PASSIVE when a source reported it")
        @JsonProperty("finding_occurrence_observation")
        FindingObservation observation,
    @Schema(description = "When the source observed it; null for an inject's detection")
        @JsonProperty("finding_occurrence_observed_at")
        Instant observedAt,
    @Schema(description = "The external source that reported it, e.g. Tenable via XTM One")
        @JsonProperty("finding_occurrence_source")
        String source,
    @Schema(description = "The source's own key of the occurrence, for a consumer's merge")
        @JsonProperty("finding_occurrence_external_id")
        String externalId,
    @Schema(description = "The platform that pushed it (xtm_one), null for an inject's detection")
        @JsonProperty("finding_occurrence_origin")
        String origin,
    @Schema(description = "When the source withdrew it; null while it stands")
        @JsonProperty("finding_occurrence_closed_at")
        Instant closedAt) {}

package io.openaev.api.findings.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record FindingFacetCountsOutput(
    @Schema(description = "Number of findings per type label, the type filter left out")
        @JsonProperty("types")
        @NotNull
        Map<String, Long> types) {}

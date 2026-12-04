package io.openaev.api.asm.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AsmFindingType;
import io.openaev.database.model.AsmSeverity;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Builder;

@Builder
public record AsmFindingOutput(
    @JsonProperty("asm_finding_id") @NotBlank String id,
    @JsonProperty("asm_finding_title") @NotBlank String title,
    @JsonProperty("asm_finding_severity") @NotNull AsmSeverity severity,
    @JsonProperty("asm_finding_type") AsmFindingType type,
    @Schema(description = "Id of the finding in the ASM source, e.g. a CVE id")
        @JsonProperty("asm_finding_external_id")
        String externalId,
    @JsonProperty("asm_finding_external_uri") String externalUri,
    @JsonProperty("asm_finding_last_seen") Instant lastSeen,
    @JsonProperty("asm_finding_asset_id") @NotBlank String assetId,
    @JsonProperty("asm_finding_status") @NotNull AsmFindingStatus status,
    @Schema(description = "The OpenAEV finding that validated it, null while not validated")
        @JsonProperty("asm_finding_finding_id")
        String findingId) {}

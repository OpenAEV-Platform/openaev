package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

public record ThreatArsenalRemediationOutput(
    @NotBlank @JsonProperty("threat_arsenal_remediation_id") String id,
    @NotBlank @JsonProperty("threat_arsenal_remediation_title") String title,
    @NotNull @JsonProperty("threat_arsenal_remediation_patch_status")
        RemediationPatchStatus patchStatus,
    @JsonProperty("threat_arsenal_remediation_no_patch_reason") String noPatchReason,
    @NotNull @JsonProperty("threat_arsenal_remediation_content") GuidanceContent content,
    @NotNull @JsonProperty("threat_arsenal_remediation_base_criticality")
        AssetCriticality baseCriticality,
    @Schema(description = "Who wrote it: a person, XTM One or a collector")
        @NotNull
        @JsonProperty("threat_arsenal_remediation_author")
        GuidanceAuthor author,
    @Schema(description = "Written for an earlier version of the action: it needs a check")
        @NotNull
        @JsonProperty("threat_arsenal_remediation_outdated")
        boolean outdated,
    @NotNull @JsonProperty("threat_arsenal_remediation_updated_at") Instant updatedAt) {}

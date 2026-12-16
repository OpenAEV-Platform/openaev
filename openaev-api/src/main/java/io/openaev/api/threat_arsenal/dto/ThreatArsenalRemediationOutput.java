package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public record ThreatArsenalRemediationOutput(
    @NotBlank @JsonProperty("threat_arsenal_remediation_id") String id,
    @NotBlank @JsonProperty("threat_arsenal_remediation_title") String title,
    @JsonProperty("threat_arsenal_remediation_summary") String summary,
    @JsonProperty("threat_arsenal_remediation_impact") String impact,
    @JsonProperty("threat_arsenal_remediation_rollback") String rollback,
    @NotNull @JsonProperty("threat_arsenal_remediation_patch_status")
        RemediationPatchStatus patchStatus,
    @JsonProperty("threat_arsenal_remediation_no_patch_reason") String noPatchReason,
    @NotNull @JsonProperty("threat_arsenal_remediation_prerequisites") List<String> prerequisites,
    @NotNull @JsonProperty("threat_arsenal_remediation_steps") List<GuidanceStep> steps,
    @NotNull @JsonProperty("threat_arsenal_remediation_references")
        List<GuidanceReference> references,
    @NotNull @JsonProperty("threat_arsenal_remediation_base_criticality")
        AssetCriticality baseCriticality,
    @Schema(description = "Who wrote it: a person or XTM One")
        @NotNull
        @JsonProperty("threat_arsenal_remediation_author")
        GuidanceAuthor author,
    @Schema(description = "Written for an earlier version of the action: it needs a check")
        @JsonProperty("threat_arsenal_remediation_outdated")
        boolean outdated,
    @NotNull @JsonProperty("threat_arsenal_remediation_updated_at") Instant updatedAt) {}

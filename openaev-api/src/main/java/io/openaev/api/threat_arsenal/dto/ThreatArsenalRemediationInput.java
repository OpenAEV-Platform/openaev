package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

/**
 * The remediation written in the threat arsenal form. It has no author field: the server decides
 * who wrote it.
 */
public record ThreatArsenalRemediationInput(
    @NotBlank @JsonProperty("threat_arsenal_remediation_title") String title,
    @JsonProperty("threat_arsenal_remediation_summary") String summary,
    @JsonProperty("threat_arsenal_remediation_impact") String impact,
    @JsonProperty("threat_arsenal_remediation_rollback") String rollback,
    @Schema(description = "PATCH by default")
        @JsonProperty("threat_arsenal_remediation_patch_status")
        RemediationPatchStatus patchStatus,
    @Schema(description = "Why there is no patch: required with NO_PATCH, refused otherwise")
        @JsonProperty("threat_arsenal_remediation_no_patch_reason")
        String noPatchReason,
    @JsonProperty("threat_arsenal_remediation_prerequisites") List<String> prerequisites,
    @Schema(description = "Steps to apply, in order")
        @JsonProperty("threat_arsenal_remediation_steps")
        List<GuidanceStep> steps,
    @JsonProperty("threat_arsenal_remediation_references") List<GuidanceReference> references,
    @JsonProperty("threat_arsenal_remediation_base_criticality") AssetCriticality baseCriticality) {

  // Answers 400 instead of letting the database check fail with a 500.
  @JsonIgnore
  @AssertTrue(message = "A reason is required when there is no patch, and only then")
  public boolean isNoPatchReasonConsistent() {
    boolean noPatch = patchStatus == RemediationPatchStatus.NO_PATCH;
    boolean hasReason = noPatchReason != null && !noPatchReason.isBlank();
    return noPatch == hasReason;
  }
}

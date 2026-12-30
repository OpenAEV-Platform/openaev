package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The remediation written in the threat arsenal form. It has no author field: the server decides
 * who wrote it.
 */
public record ThreatArsenalRemediationInput(
    @NotBlank
        @Size(max = GuidanceContent.MAX_LINE)
        @JsonProperty("threat_arsenal_remediation_title")
        String title,
    @Schema(description = "PATCH by default")
        @JsonProperty("threat_arsenal_remediation_patch_status")
        RemediationPatchStatus patchStatus,
    @Schema(description = "Why there is no patch: required with NO_PATCH, refused otherwise")
        @Size(max = GuidanceContent.MAX_TEXT)
        @JsonProperty("threat_arsenal_remediation_no_patch_reason")
        String noPatchReason,
    @Valid @JsonProperty("threat_arsenal_remediation_content") GuidanceContent content,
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

package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.remediation.ThreatArsenalRemediationReference;
import io.openaev.database.model.remediation.ThreatArsenalRemediationStep;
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
    @NotNull @JsonProperty("threat_arsenal_remediation_prerequisites") List<String> prerequisites,
    @NotNull @JsonProperty("threat_arsenal_remediation_steps")
        List<ThreatArsenalRemediationStep> steps,
    @NotNull @JsonProperty("threat_arsenal_remediation_references")
        List<ThreatArsenalRemediationReference> references,
    @NotNull @JsonProperty("threat_arsenal_remediation_base_criticality")
        AssetCriticality baseCriticality,
    @Schema(description = "Who wrote it: a person, XTM One, or XTM One before the action changed")
        @NotNull
        @JsonProperty("threat_arsenal_remediation_author")
        DetectionRemediation.AUTHOR_RULE author,
    @NotNull @JsonProperty("threat_arsenal_remediation_updated_at") Instant updatedAt) {}

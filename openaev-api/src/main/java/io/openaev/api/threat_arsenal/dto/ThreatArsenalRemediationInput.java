package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.remediation.ThreatArsenalRemediationReference;
import io.openaev.database.model.remediation.ThreatArsenalRemediationStep;
import io.swagger.v3.oas.annotations.media.Schema;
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
    @JsonProperty("threat_arsenal_remediation_prerequisites") List<String> prerequisites,
    @Schema(description = "Steps to apply, in order")
        @JsonProperty("threat_arsenal_remediation_steps")
        List<ThreatArsenalRemediationStep> steps,
    @JsonProperty("threat_arsenal_remediation_references")
        List<ThreatArsenalRemediationReference> references,
    @JsonProperty("threat_arsenal_remediation_base_criticality")
        AssetCriticality baseCriticality) {}

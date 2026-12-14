package io.openaev.database.model.remediation;

import com.fasterxml.jackson.annotation.JsonProperty;

/** One step of a remediation, in the order the list gives. */
public record ThreatArsenalRemediationStep(
    @JsonProperty("step_title") String title,
    @JsonProperty("step_description") String description,
    @JsonProperty("step_command") String command,
    @JsonProperty("step_change_risk") ChangeRisk changeRisk,
    @JsonProperty("step_change_risk_reason") String changeRiskReason) {

  /** How likely applying the step breaks something on the host. */
  public enum ChangeRisk {
    LOW,
    MEDIUM,
    HIGH
  }
}

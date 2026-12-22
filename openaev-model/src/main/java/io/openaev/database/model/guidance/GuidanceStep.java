package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import java.io.Serializable;

/** One step of a remediation or a mitigation, in the order the list gives. */
public record GuidanceStep(
    @NotBlank @JsonProperty("step_title") String title,
    @JsonProperty("step_description") String description,
    @JsonProperty("step_command") String command,
    @JsonProperty("step_change_risk") ChangeRisk changeRisk,
    @JsonProperty("step_change_risk_reason") String changeRiskReason)
    implements Serializable {

  /** How likely applying the step breaks something on the host. */
  public enum ChangeRisk {
    LOW,
    MEDIUM,
    HIGH
  }
}

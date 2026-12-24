package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.Serializable;

/** One step of a remediation or a mitigation, in the order the list gives. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GuidanceStep(
    @NotBlank @Size(max = GuidanceContent.MAX_LINE) @JsonProperty("step_title") String title,
    @Size(max = GuidanceContent.MAX_TEXT) @JsonProperty("step_description") String description,
    @Size(max = GuidanceContent.MAX_TEXT) @JsonProperty("step_command") String command,
    @JsonProperty("step_change_risk") ChangeRisk changeRisk,
    @Size(max = GuidanceContent.MAX_LINE) @JsonProperty("step_change_risk_reason")
        String changeRiskReason)
    implements Serializable {

  /** How likely applying the step breaks something on the host. */
  public enum ChangeRisk {
    LOW,
    MEDIUM,
    HIGH
  }
}

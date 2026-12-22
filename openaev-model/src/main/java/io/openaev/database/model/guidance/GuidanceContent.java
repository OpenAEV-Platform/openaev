package io.openaev.database.model.guidance;

import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.Serializable;
import java.util.List;

/** The body of a remediation or a mitigation card: what to do, what it costs, how to undo it. */
public record GuidanceContent(
    @JsonProperty("guidance_summary") String summary,
    @JsonProperty("guidance_steps") List<@NotNull @Valid GuidanceStep> steps,
    @JsonProperty("guidance_rules") List<GuidanceRule> rules,
    @JsonProperty("guidance_prerequisites") List<@NotBlank String> prerequisites,
    @JsonProperty("guidance_impact") String impact,
    @JsonProperty("guidance_rollback") String rollback,
    @JsonProperty("guidance_references") List<@NotNull @Valid GuidanceReference> references)
    implements Serializable {

  public GuidanceContent {
    steps = requireNonNullElse(steps, List.of());
    rules = requireNonNullElse(rules, List.of());
    prerequisites = requireNonNullElse(prerequisites, List.of());
    references = requireNonNullElse(references, List.of());
  }

  public static GuidanceContent empty() {
    return new GuidanceContent(null, null, null, null, null, null, null);
  }
}

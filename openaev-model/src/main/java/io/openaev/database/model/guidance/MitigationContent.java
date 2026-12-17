package io.openaev.database.model.guidance;

import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.Serializable;
import java.util.List;

/** The body of a mitigation card, the same for every kind of mitigation. */
public record MitigationContent(
    @JsonProperty("mitigation_summary") String summary,
    @JsonProperty("mitigation_steps") List<GuidanceStep> steps,
    @JsonProperty("mitigation_rules") List<MitigationRule> rules,
    @JsonProperty("mitigation_prerequisites") List<String> prerequisites,
    @JsonProperty("mitigation_impact") String impact,
    @JsonProperty("mitigation_rollback") String rollback,
    @JsonProperty("mitigation_references") List<GuidanceReference> references)
    implements Serializable {

  public MitigationContent {
    steps = requireNonNullElse(steps, List.of());
    rules = requireNonNullElse(rules, List.of());
    prerequisites = requireNonNullElse(prerequisites, List.of());
    references = requireNonNullElse(references, List.of());
  }

  public static MitigationContent empty() {
    return new MitigationContent(null, null, null, null, null, null, null);
  }
}

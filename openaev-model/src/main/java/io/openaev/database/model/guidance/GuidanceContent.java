package io.openaev.database.model.guidance;

import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.Serializable;
import java.util.List;

/** The body of a remediation or a mitigation card: what to do, what it costs, how to undo it. */
// Read leniently: a stored value with a key this version does not know (after a rollback) still
// loads.
@JsonIgnoreProperties(ignoreUnknown = true)
public record GuidanceContent(
    @Size(max = MAX_TEXT) @JsonProperty("guidance_summary") String summary,
    @Size(max = MAX_ITEMS) @JsonProperty("guidance_steps") List<@NotNull @Valid GuidanceStep> steps,
    @Size(max = MAX_ITEMS) @JsonProperty("guidance_rules") List<@NotNull @Valid GuidanceRule> rules,
    @Size(max = MAX_ITEMS) @JsonProperty("guidance_prerequisites")
        List<@NotBlank @Size(max = MAX_LINE) String> prerequisites,
    @Size(max = MAX_TEXT) @JsonProperty("guidance_impact") String impact,
    @Size(max = MAX_TEXT) @JsonProperty("guidance_rollback") String rollback,
    @Size(max = MAX_ITEMS) @JsonProperty("guidance_references")
        List<@NotNull @Valid GuidanceReference> references)
    implements Serializable {

  // Bounds of what a request may store: the content is read on every view of its action.
  public static final int MAX_TEXT = 10_000;
  public static final int MAX_LINE = 1_000;
  public static final int MAX_ITEMS = 50;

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

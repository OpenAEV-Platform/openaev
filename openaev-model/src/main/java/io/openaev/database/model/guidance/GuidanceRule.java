package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.Serializable;

/** A detection or prevention rule, shown whole: a SIEM query, an EDR rule or a Sigma rule. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GuidanceRule(
    @Size(max = GuidanceContent.MAX_LINE) @JsonProperty("rule_language") String language,
    @NotBlank @Size(max = GuidanceContent.MAX_TEXT) @JsonProperty("rule_content") String content)
    implements Serializable {}

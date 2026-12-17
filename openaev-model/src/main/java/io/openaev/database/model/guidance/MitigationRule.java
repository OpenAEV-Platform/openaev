package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.Serializable;

/** A detection or prevention rule, shown whole: a SIEM query, an EDR rule or a Sigma rule. */
public record MitigationRule(
    @JsonProperty("rule_language") String language, @JsonProperty("rule_content") String content)
    implements Serializable {}

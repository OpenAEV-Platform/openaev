package io.openaev.database.model.remediation;

import com.fasterxml.jackson.annotation.JsonProperty;

/** A link to a source that backs a remediation, such as a vendor advisory. */
public record ThreatArsenalRemediationReference(
    @JsonProperty("reference_label") String label, @JsonProperty("reference_url") String url) {}

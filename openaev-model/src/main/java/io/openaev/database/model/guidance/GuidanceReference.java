package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.Serializable;

/** A link to a source that backs a remediation or a mitigation, such as a vendor advisory. */
public record GuidanceReference(
    @JsonProperty("reference_label") String label, @JsonProperty("reference_url") String url)
    implements Serializable {}

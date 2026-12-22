package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.io.Serializable;

/** A link to a source that backs a remediation or a mitigation, such as a vendor advisory. */
public record GuidanceReference(
    @JsonProperty("reference_label") String label,
    // The front shows it as a link: any other scheme, such as javascript:, would run on click.
    @NotBlank
        @Pattern(regexp = "(?i)^https?://\\S+$", message = "must be an http or https URL")
        @JsonProperty("reference_url")
        String url)
    implements Serializable {}

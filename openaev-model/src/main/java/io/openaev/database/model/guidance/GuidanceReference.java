package io.openaev.database.model.guidance;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.Serializable;

/** A link to a source that backs a remediation or a mitigation, such as a vendor advisory. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GuidanceReference(
    @Size(max = GuidanceContent.MAX_LINE) @JsonProperty("reference_label") String label,
    // The front shows it as a link: any other scheme, such as javascript:, would run on click.
    @NotBlank
        @Size(max = 2048)
        @Pattern(regexp = "(?i)^https?://\\S+$", message = "must be an http or https URL")
        @JsonProperty("reference_url")
        String url)
    implements Serializable {}

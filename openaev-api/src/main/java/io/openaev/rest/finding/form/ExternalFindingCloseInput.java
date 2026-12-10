package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/** The occurrences an external source withdraws (#10469), by its own keys. */
public record ExternalFindingCloseInput(
    @Schema(description = "The source that reported them") @JsonProperty("source") @NotBlank
        String source,
    @JsonProperty("external_ids") @NotEmpty @Size(max = 1000) List<@NotBlank String> externalIds) {}

package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/** A batch of findings one external source reports (#10469). */
public record ExternalFindingIngestInput(
    @Schema(description = "The source, shown on the finding, e.g. \"Tenable via XTM One\"")
        @JsonProperty("source")
        @NotBlank
        @Size(max = 255)
        String source,
    @Schema(description = "The platform that pushes the batch, e.g. xtm_one: its loop guard key")
        @JsonProperty("origin")
        @Size(max = 64)
        String origin,
    @JsonProperty("findings") @NotEmpty @Size(max = 1000) @Valid
        List<ExternalFindingInput> findings) {}

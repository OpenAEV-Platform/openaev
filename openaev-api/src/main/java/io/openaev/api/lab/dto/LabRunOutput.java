package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.lab.LabRunMode;
import io.openaev.database.model.lab.LabRunStatus;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record LabRunOutput(
    @JsonProperty("lab_run_id") @NotBlank String id,
    @JsonProperty("lab_run_mode") @NotNull LabRunMode mode,
    @JsonProperty("lab_run_status") @NotNull LabRunStatus status,
    @JsonProperty("lab_run_inject")
        @Schema(description = "The copy of the atomic testing the run executes")
        @NotBlank
        String injectId,
    @JsonProperty("lab_run_vms") @ArraySchema(schema = @Schema(type = "string")) @NotNull
        List<String> vms,
    @JsonProperty("lab_run_error") @Schema(description = "Why the run failed, when it did")
        String error) {}

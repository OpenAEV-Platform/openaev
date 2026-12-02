package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.lab.LabRunMode;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record LabRunCreateInput(
    @JsonProperty("lab_run_mode") @NotNull LabRunMode mode,
    @JsonProperty("lab_asset_ids")
        @ArraySchema(schema = @Schema(type = "string"))
        @Schema(description = "The lab VMs picked, for LAB_VMS only")
        List<String> labAssetIds,
    @JsonProperty("lab_run_relaunch")
        @Schema(description = "Deletes the atomic testing once copied, as a relaunch does")
        boolean relaunch) {}

package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Endpoint;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record LabVmOutput(
    @JsonProperty("lab_vm_asset_id") @NotBlank String assetId,
    @JsonProperty("lab_vm_name") @NotBlank String name,
    @JsonProperty("lab_vm_platform") @NotNull Endpoint.PLATFORM_TYPE platform,
    @JsonProperty("lab_vm_arch") Endpoint.PLATFORM_ARCH arch,
    @JsonProperty("lab_vm_busy")
        @Schema(description = "Used by an open lab run: a lab VM runs one test at a time")
        boolean busy) {}

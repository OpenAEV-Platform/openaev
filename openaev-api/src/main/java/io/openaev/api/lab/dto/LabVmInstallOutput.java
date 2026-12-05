package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.lab.LabVmInstallStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record LabVmInstallOutput(
    @JsonProperty("lab_vm_install_name")
        @NotBlank
        @Schema(description = "The VM name, its hostname once the agent has registered")
        String name,
    @JsonProperty("lab_vm_install_status") @NotNull LabVmInstallStatus status,
    @JsonProperty("lab_vm_install_endpoint_id")
        @Schema(description = "The endpoint of the VM, once its agent has registered")
        String endpointId,
    @JsonProperty("lab_vm_install_error") @Schema(description = "Why the installation failed")
        String error) {}

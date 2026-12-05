package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record LabVmsOutput(
    @JsonProperty("lab_vms") @NotNull List<LabVmOutput> labVms,
    @JsonProperty("lab_disposable") @NotNull LabDisposableOutput disposable) {}

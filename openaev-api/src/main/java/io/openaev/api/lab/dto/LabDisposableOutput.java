package io.openaev.api.lab.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Endpoint;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** What a dry run of the atomic testing would create. */
public record LabDisposableOutput(
    @JsonProperty("lab_disposable_platforms")
        @Schema(description = "One VM each: the payload's platforms the lab provider runs")
        @NotNull
        List<Endpoint.PLATFORM_TYPE> platforms,
    @JsonProperty("lab_disposable_running_vms") int runningVms,
    @JsonProperty("lab_disposable_max_vms") int maxVms,
    @JsonProperty("lab_disposable_unavailable_reason")
        @Schema(description = "Why the platform's machine cannot create VMs; null when it can")
        String unavailableReason) {}

package io.openaev.api.chaining.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalAction;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionFullOutput;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(
    description =
        "What an action of a workflow step runs, as the threat arsenal shows it: its summary and"
            + " its full details (payload, arguments, prerequisites, cleanup).")
public record WorkflowActionDetailsOutput(
    @Schema(description = "Action summary: labels, platforms, tags, domains, author")
        @JsonProperty("action")
        @NotNull
        ThreatArsenalAction action,
    @Schema(description = "Action full details, payload included")
        @JsonProperty("action_details")
        @NotNull
        ThreatArsenalActionFullOutput details) {}

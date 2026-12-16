package io.openaev.api.mitigation.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * A mitigation written on an action or an inject. It has no author field: the server decides who
 * wrote it.
 */
public record MitigationInput(
    @NotBlank @JsonProperty("mitigation_name") String name,
    @JsonProperty("mitigation_description") String description,
    @NotNull @JsonProperty("mitigation_control_type") MitigationControlType controlType,
    @Schema(description = "Id of the vendor's security platform; empty when generic")
        @JsonProperty("mitigation_security_platform")
        String securityPlatformId,
    @JsonProperty("mitigation_platform") Endpoint.PLATFORM_TYPE platform,
    @JsonProperty("mitigation_architecture") Endpoint.PLATFORM_ARCH architecture,
    @JsonProperty("mitigation_privilege") Agent.PRIVILEGE privilege,
    @JsonProperty("mitigation_os_version") String osVersion,
    @JsonProperty("mitigation_content") String content,
    @JsonProperty("mitigation_steps") List<GuidanceStep> steps,
    @JsonProperty("mitigation_references") List<GuidanceReference> references,
    @Schema(description = "Id of the asset the mitigation is about; inject mitigations only")
        @JsonProperty("mitigation_asset_id")
        String assetId) {}

package io.openaev.api.mitigation.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.MitigationContent;
import io.openaev.database.model.guidance.MitigationDetails;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

/** One mitigation of a list that mixes the three kinds: the type says which fields are set. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MitigationOutput(
    @NotBlank @JsonProperty("mitigation_id") String id,
    @Schema(description = "COLLECTOR, ACTION or INJECT") @NotBlank @JsonProperty("mitigation_type")
        String type,
    @NotBlank @JsonProperty("mitigation_name") String name,
    @JsonProperty("mitigation_description") String description,
    @JsonProperty("mitigation_control_type") MitigationControlType controlType,
    @JsonProperty("mitigation_security_platform") String securityPlatformId,
    @JsonProperty("mitigation_platform") Endpoint.PLATFORM_TYPE platform,
    @JsonProperty("mitigation_architecture") Endpoint.PLATFORM_ARCH architecture,
    @JsonProperty("mitigation_privilege") Agent.PRIVILEGE privilege,
    @JsonProperty("mitigation_os_version") String osVersion,
    @NotNull @JsonProperty("mitigation_content") MitigationContent content,
    @JsonProperty("mitigation_details") MitigationDetails details,
    @Schema(description = "Who wrote it: a person, the AI or a collector")
        @JsonProperty("mitigation_author")
        GuidanceAuthor author,
    @Schema(description = "Written for an earlier version of the action: it needs a check")
        @JsonProperty("mitigation_outdated")
        boolean outdated,
    @Schema(description = "Rating of the weakness given by XTM One")
        @JsonProperty("mitigation_base_criticality")
        AssetCriticality baseCriticality,
    @Schema(description = "The base rating combined with the most critical asset")
        @JsonProperty("mitigation_criticality")
        AssetCriticality criticality,
    @Schema(description = "Id of the mitigation in its collector; absent on other kinds")
        @JsonProperty("mitigation_external_id")
        String externalId,
    @Schema(description = "The collector that imported it, by name or id; absent on other kinds")
        @JsonProperty("mitigation_source")
        String source,
    @ArraySchema(schema = @Schema(type = "string")) @JsonProperty("mitigation_attack_patterns")
        List<String> attackPatternIds,
    @Schema(description = "The asset it is about; inject mitigations only")
        @JsonProperty("mitigation_asset_id")
        String assetId,
    @NotNull @JsonProperty("mitigation_updated_at") Instant updatedAt) {}

package io.openaev.api.mitigation.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;
import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.guidance.MitigationContent;
import io.openaev.database.model.guidance.MitigationDetails;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

/**
 * One input for every kind of mitigation. Each route takes the fields of its kind and refuses the
 * others. It has no author or criticality field: the server sets them.
 */
public record MitigationInput(
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("mitigation_name") String name,
    @JsonProperty("mitigation_description") String description,
    @Schema(description = "Required on action and inject mitigations")
        @JsonProperty("mitigation_control_type")
        MitigationControlType controlType,
    @Schema(description = "Id of the vendor's security platform; empty when generic")
        @JsonProperty("mitigation_security_platform")
        String securityPlatformId,
    @JsonProperty("mitigation_platform") Endpoint.PLATFORM_TYPE platform,
    @JsonProperty("mitigation_architecture") Endpoint.PLATFORM_ARCH architecture,
    @JsonProperty("mitigation_privilege") Agent.PRIVILEGE privilege,
    @JsonProperty("mitigation_os_version") String osVersion,
    @JsonProperty("mitigation_content") MitigationContent content,
    @JsonProperty("mitigation_details") MitigationDetails details,
    @Schema(description = "Id of the asset the mitigation is about; inject mitigations only")
        @JsonProperty("mitigation_asset_id")
        String assetId,
    @Schema(description = "Id of the mitigation in its collector; collector mitigations only")
        @JsonProperty("mitigation_external_id")
        String externalId,
    @Schema(
            description =
                "The collector that imported it, by name or id; collector mitigations only")
        @JsonProperty("mitigation_source")
        String source,
    @ArraySchema(schema = @Schema(type = "string")) @JsonProperty("mitigation_attack_patterns")
        List<String> attackPatternsIds) {

  public MitigationInput {
    content = requireNonNullElse(content, MitigationContent.empty());
    attackPatternsIds = requireNonNullElse(attackPatternsIds, List.of());
  }
}

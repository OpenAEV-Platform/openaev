package io.openaev.api.mitigation.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;
import static io.openaev.config.AppConfig.MAX_255_MESSAGE;
import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.guidance.MitigationDetails;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.apache.commons.lang3.StringUtils;

public record MitigationInput(
    @NotBlank(message = MANDATORY_MESSAGE)
        @Size(max = 255, message = MAX_255_MESSAGE)
        @JsonProperty("mitigation_name")
        String name,
    @JsonProperty("mitigation_description") String description,
    @Schema(description = "Control Types like: Prevention, Detection or Hardening")
        @JsonProperty("mitigation_control_type")
        MitigationControlType controlType,
    @Schema(description = "Id of the vendor's security platform; empty when generic")
        @JsonProperty("mitigation_security_platform")
        String securityPlatformId,
    @JsonProperty("mitigation_platform") Endpoint.PLATFORM_TYPE platform,
    @JsonProperty("mitigation_architecture") Endpoint.PLATFORM_ARCH architecture,
    @JsonProperty("mitigation_privilege") Agent.PRIVILEGE privilege,
    @JsonProperty("mitigation_os_version") String osVersion,
    @Valid @JsonProperty("mitigation_content") GuidanceContent content,
    @Valid @JsonProperty("mitigation_details") MitigationDetails details,
    @Schema(description = "Id of the asset the mitigation is about; inject mitigations only")
        @JsonProperty("mitigation_asset_id")
        String assetId,
    @Schema(description = "Id of the mitigation in its collector; collector mitigations only")
        @JsonProperty("mitigation_external_id")
        @Size(max = 255, message = MAX_255_MESSAGE)
        String externalId,
    @Schema(
            description =
                "The collector that imported it, by name or id; collector mitigations only")
        @JsonProperty("mitigation_source")
        @Size(max = 255, message = MAX_255_MESSAGE)
        String source,
    @ArraySchema(
            schema = @Schema(type = "string"),
            arraySchema =
                @Schema(description = "Required for collector mitigations, even when empty"))
        @JsonProperty("mitigation_attack_patterns")
        List<String> attackPatternsIds) {

  public MitigationInput {
    content = requireNonNullElse(content, GuidanceContent.empty());
    // The unique index of the action templates tells an empty text from no value.
    osVersion = StringUtils.trimToNull(osVersion);
  }
}

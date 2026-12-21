package io.openaev.api.tenant_settings.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
public record SecurityCoverageSettingsOutput(
    @JsonProperty("security_coverage_require_soc_approval")
        @Schema(
            description =
                "Whether the rule applies: false without an Enterprise Edition license, even when"
                    + " the tenant turned it on",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean requireSocApproval) {}

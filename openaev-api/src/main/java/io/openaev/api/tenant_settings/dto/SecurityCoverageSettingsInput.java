package io.openaev.api.tenant_settings.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record SecurityCoverageSettingsInput(
    @JsonProperty("security_coverage_require_soc_approval")
        @Schema(
            description =
                "Whether the scenarios created from an automated OpenCTI Security Coverage wait"
                    + " for a Launch instead of starting on their own")
        @NotNull
        Boolean requireSocApproval) {}

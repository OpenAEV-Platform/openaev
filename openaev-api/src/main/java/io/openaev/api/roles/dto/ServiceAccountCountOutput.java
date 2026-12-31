package io.openaev.api.roles.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;

public record ServiceAccountCountOutput(
    @JsonProperty("service_account_count") @NotNull long count) {}

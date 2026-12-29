package io.openaev.api.roles.dto;

import static io.openaev.api.users.dto.UserOutput.ALIAS_EMAIL;
import static io.openaev.api.users.dto.UserOutput.ALIAS_FIRSTNAME;
import static io.openaev.api.users.dto.UserOutput.ALIAS_ID;
import static io.openaev.api.users.dto.UserOutput.ALIAS_LASTNAME;
import static io.openaev.api.users.dto.UserOutput.ALIAS_TYPE;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.UserType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record ServiceAccountOutput(
    @JsonProperty(ALIAS_ID) @NotBlank String id,
    @JsonProperty(ALIAS_EMAIL) @NotBlank String email,
    @JsonProperty(ALIAS_FIRSTNAME) String firstname,
    @JsonProperty(ALIAS_LASTNAME) String lastname,
    @JsonProperty(ALIAS_TYPE) @NotNull UserType type) {}

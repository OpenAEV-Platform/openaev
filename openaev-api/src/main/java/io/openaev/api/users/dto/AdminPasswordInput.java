package io.openaev.api.users.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;

/** The password a platform administrator sets for another user. */
@Builder
public record AdminPasswordInput(
    @JsonProperty("password")
        @NotBlank(message = MANDATORY_MESSAGE)
        @Schema(description = "The new password")
        String password,
    @JsonProperty("password_validation")
        @NotBlank(message = MANDATORY_MESSAGE)
        @Schema(description = "The new password again, to check it was typed well")
        String passwordValidation,
    @JsonProperty("password_change_required")
        @Schema(
            description =
                "Whether the user must change this password at the next login, true when absent")
        Boolean passwordChangeRequired) {

  public AdminPasswordInput {
    passwordChangeRequired = passwordChangeRequired == null || passwordChangeRequired;
  }
}

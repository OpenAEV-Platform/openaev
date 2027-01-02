package io.openaev.api.users.dto;

import static io.openaev.api.users.dto.UserOutput.ALIAS_ADMIN;
import static io.openaev.api.users.dto.UserOutput.ALIAS_EMAIL;
import static io.openaev.api.users.dto.UserOutput.ALIAS_FIRSTNAME;
import static io.openaev.api.users.dto.UserOutput.ALIAS_LASTNAME;
import static io.openaev.api.users.dto.UserOutput.ALIAS_ORGANIZATION;
import static io.openaev.api.users.dto.UserOutput.ALIAS_PASSWORD_CHANGE_REQUIRED;
import static io.openaev.api.users.dto.UserOutput.ALIAS_PGP_KEY;
import static io.openaev.api.users.dto.UserOutput.ALIAS_PHONE;
import static io.openaev.api.users.dto.UserOutput.ALIAS_PHONE2;
import static io.openaev.api.users.dto.UserOutput.ALIAS_TAGS;
import static io.openaev.api.users.dto.UserOutput.ALIAS_TENANTS;
import static io.openaev.api.users.dto.UserOutput.ALIAS_TYPE;
import static io.openaev.config.AppConfig.EMAIL_FORMAT;
import static io.openaev.config.AppConfig.PHONE_FORMAT;
import static io.openaev.config.AppConfig.PHONE_REGEXP;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.UserType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import lombok.Builder;

@Builder
public record UserInput(
    @JsonProperty(ALIAS_EMAIL) @NotBlank @Email(message = EMAIL_FORMAT) String email,
    @JsonProperty(ALIAS_FIRSTNAME) String firstname,
    @JsonProperty(ALIAS_LASTNAME) String lastname,
    @JsonProperty(ALIAS_PLAIN_PASSWORD) String plainPassword,
    @JsonProperty(ALIAS_PASSWORD_CHANGE_REQUIRED)
        @Schema(
            description =
                "Whether the initial password must be changed at the first login, true when absent."
                    + " Read at creation only, with an initial password")
        Boolean passwordChangeRequired,
    @JsonProperty(ALIAS_PGP_KEY) String pgpKey,
    @JsonProperty(ALIAS_PHONE) @Pattern(regexp = PHONE_REGEXP, message = PHONE_FORMAT) String phone,
    @JsonProperty(ALIAS_PHONE2) @Pattern(regexp = PHONE_REGEXP, message = PHONE_FORMAT)
        String phone2,
    @JsonProperty(ALIAS_ORGANIZATION) String organizationId,
    @JsonProperty(ALIAS_TAGS) List<String> tagIds,
    @JsonProperty(ALIAS_ADMIN) boolean admin,
    @JsonProperty(ALIAS_TENANTS) List<String> tenantIds,
    @JsonProperty(ALIAS_TYPE) UserType type) {
  /** Input-only: password is optional at creation and never returned by any endpoint. */
  public static final String ALIAS_PLAIN_PASSWORD = "user_plain_password";

  public UserInput {
    type = type == null ? UserType.STANDARD : type;
    passwordChangeRequired = passwordChangeRequired == null || passwordChangeRequired;
  }
}

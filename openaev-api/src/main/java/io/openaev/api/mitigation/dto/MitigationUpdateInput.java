package io.openaev.api.mitigation.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record MitigationUpdateInput(
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("mitigation_name") String name,
    @JsonProperty("mitigation_description") String description,
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("mitigation_external_id")
        String externalId,
    @JsonProperty("mitigation_attack_patterns") List<String> attackPatternsIds) {

  public MitigationUpdateInput {
    attackPatternsIds = attackPatternsIds == null ? List.of() : attackPatternsIds;
  }
}

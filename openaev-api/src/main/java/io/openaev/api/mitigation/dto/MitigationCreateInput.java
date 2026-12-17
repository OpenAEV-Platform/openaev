package io.openaev.api.mitigation.dto;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record MitigationCreateInput(
    @Schema(description = "STIX id of the source object, when the collector has one")
        @JsonProperty("mitigation_stix_id")
        String stixId,
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("mitigation_name") String name,
    @JsonProperty("mitigation_description") String description,
    @NotBlank(message = MANDATORY_MESSAGE) @JsonProperty("mitigation_external_id")
        String externalId,
    @JsonProperty("mitigation_log_sources") List<String> logSources,
    @JsonProperty("mitigation_threat_hunting_techniques") String threatHuntingTechniques,
    @JsonProperty("mitigation_attack_patterns") List<String> attackPatternsIds) {

  public MitigationCreateInput {
    logSources = logSources == null ? List.of() : logSources;
    attackPatternsIds = attackPatternsIds == null ? List.of() : attackPatternsIds;
  }
}

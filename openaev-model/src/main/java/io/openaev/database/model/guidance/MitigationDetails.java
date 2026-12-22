package io.openaev.database.model.guidance;

import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.Serializable;
import java.util.List;

/**
 * Where a mitigation comes from, shown on its card and never filtered on: each source fills only
 * its own fields.
 */
public record MitigationDetails(
    @JsonProperty("mitigation_stix_id") String stixId,
    @JsonProperty("mitigation_log_sources") List<String> logSources,
    @JsonProperty("mitigation_threat_hunting_techniques") String threatHuntingTechniques,
    @JsonProperty("mitigation_source_author") String sourceAuthor,
    @JsonProperty("mitigation_source_license") String sourceLicense,
    @JsonProperty("mitigation_source_url") String sourceUrl,
    @JsonProperty("mitigation_source_version") String sourceVersion,
    @JsonProperty("mitigation_logsource_product") String logsourceProduct,
    @JsonProperty("mitigation_logsource_category") String logsourceCategory,
    @JsonProperty("mitigation_logsource_service") String logsourceService,
    @JsonProperty("mitigation_rule_level") String ruleLevel,
    @JsonProperty("mitigation_rule_status") String ruleStatus,
    @JsonProperty("mitigation_rule_modified_at") String ruleModifiedAt,
    @JsonProperty("mitigation_content_hash") String contentHash,
    @JsonProperty("mitigation_generation_id") String generationId)
    implements Serializable {

  public MitigationDetails {
    logSources = requireNonNullElse(logSources, List.of());
  }
}

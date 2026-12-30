package io.openaev.database.model.guidance;

import static java.util.Objects.requireNonNullElse;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.Serializable;
import java.util.List;

/**
 * Where a mitigation comes from, shown on its card and never filtered on: each source fills only
 * its own fields.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MitigationDetails(
    @JsonProperty("mitigation_stix_id") String stixId,
    @JsonProperty("mitigation_log_sources") List<String> logSources,
    @JsonProperty("mitigation_threat_hunting_techniques") String threatHuntingTechniques,
    @JsonProperty("mitigation_source_author") String sourceAuthor,
    @JsonProperty("mitigation_source_license") String sourceLicense,
    // The front shows it as a link: any other scheme, such as javascript:, would run on click.
    @Size(max = 2048)
        @Pattern(regexp = "(?i)^https?://\\S+$", message = "must be an http or https URL")
        @JsonProperty("mitigation_source_url")
        String sourceUrl,
    @JsonProperty("mitigation_source_version") String sourceVersion,
    @JsonProperty("mitigation_logsource_product") String logsourceProduct,
    @JsonProperty("mitigation_logsource_category") String logsourceCategory,
    @JsonProperty("mitigation_logsource_service") String logsourceService,
    @JsonProperty("mitigation_rule_level") String ruleLevel,
    @JsonProperty("mitigation_rule_status") String ruleStatus,
    @JsonProperty("mitigation_rule_modified_at") String ruleModifiedAt)
    implements Serializable {

  public MitigationDetails {
    logSources = requireNonNullElse(logSources, List.of());
  }
}

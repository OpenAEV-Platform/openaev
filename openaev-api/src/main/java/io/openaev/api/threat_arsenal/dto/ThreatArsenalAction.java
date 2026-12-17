package io.openaev.api.threat_arsenal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Endpoint;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.payload.output.PayloadSimple;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import lombok.Data;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@Data
public class ThreatArsenalAction extends InjectorContractBaseOutput {
  @Schema(description = "Labels")
  @JsonProperty("action_labels")
  private Map<String, String> labels;

  @Schema(description = "Payload attached")
  @JsonProperty("action_payload")
  private PayloadSimple payload;

  @Schema(description = "Version of the attached payload")
  @JsonProperty("action_payload_version")
  private String payloadVersion;

  @Schema(description = "The attached payload comes from the Filigran catalogue")
  @JsonProperty("action_payload_managed")
  private Boolean payloadManaged;

  @Schema(description = "The attached payload version is revoked in the tenant")
  @JsonProperty("action_payload_revoked")
  private Boolean payloadRevoked;

  @Schema(description = "The attached payload is a customized copy of a Filigran payload")
  @JsonProperty("action_payload_customized")
  private Boolean payloadCustomized;

  @Schema(description = "Injector type")
  @JsonProperty("action_injector_type")
  private String injectorType;

  @NotEmpty
  @Schema(description = "Domain IDs")
  @JsonProperty("action_domains_ids")
  private Set<String> domains;

  @NotEmpty
  @Schema(description = "Attack Patterns IDs")
  @JsonProperty("action_attack_patterns_ids")
  private Set<String> attackPatterns;

  @Schema(description = "Platforms")
  @JsonProperty("action_platforms")
  private Endpoint.PLATFORM_TYPE[] platforms;

  @Schema(description = "Tags Ids")
  @JsonProperty("action_tags_ids")
  private Set<String> tags;

  // Set by a save that created a new version (ADR-018).
  @Schema(description = "Action of the version this save replaced, when it created a version")
  @JsonProperty("action_previous_version_id")
  private String previousVersionActionId;

  @Schema(description = "Injects and chained steps still on the previous version")
  @JsonProperty("action_previous_version_usages")
  private Integer previousVersionUsages;

  // Author of the underlying payload (a user, a team or an organization),
  // surfaced here so the Threat Arsenal can display and filter by author.
  // Null for contracts whose payload has no author, and for payload-less
  // built-in contracts (the UI presents those as authored by Filigran).
  @Schema(description = "Author id (user, team or organization)")
  @JsonProperty("action_author")
  private String authorId;

  @Schema(description = "Author display name")
  @JsonProperty("action_author_name")
  private String authorName;

  @Schema(description = "Author type: user, team or organization")
  @JsonProperty("action_author_type")
  private String authorType;

  @NotBlank
  @Schema(description = "Id the action's grants target: its payload identity, else the contract")
  @JsonProperty("action_grant_resource_id")
  private String grantResourceId;

  public ThreatArsenalAction(
      String id,
      String externalId,
      Instant updatedAt,
      Map<String, String> labels,
      String injectorType,
      String[] domains,
      Endpoint.PLATFORM_TYPE[] platforms,
      String[] tags,
      @Nullable PayloadSimple payloadSimple,
      String payloadVersion,
      Boolean payloadManaged,
      Boolean payloadRevoked,
      Boolean payloadCustomized,
      String[] attackPatterns,
      String authorId,
      String authorName,
      String authorType,
      String grantResourceId) {
    super(id, externalId, updatedAt);
    this.setLabels(labels);
    this.setInjectorType(injectorType);
    this.setDomains(domains != null ? new HashSet<>(Arrays.asList(domains)) : new HashSet<>());
    this.setPlatforms(platforms);
    this.setTags(tags != null ? new HashSet<>(Arrays.asList(tags)) : new HashSet<>());
    this.setPayload(payloadSimple);
    this.setPayloadVersion(payloadVersion);
    this.setPayloadManaged(payloadManaged);
    this.setPayloadRevoked(payloadRevoked);
    this.setPayloadCustomized(payloadCustomized);
    this.setAttackPatterns(
        attackPatterns != null ? new HashSet<>(Arrays.asList(attackPatterns)) : new HashSet<>());
    this.setAuthorId(authorId);
    this.setAuthorName(authorName);
    this.setAuthorType(authorType);
    this.setGrantResourceId(grantResourceId);
  }
}

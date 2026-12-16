package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.openaev.annotation.Queryable;
import io.openaev.helper.MultiIdListSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Type;

/**
 * A mitigation imported by a collector (MITRE ATT&CK, MITRE ATLAS, SigmaHQ). Only the collector
 * writes it, through the upsert; an action finds it through the attack patterns they share.
 */
@Getter
@Setter
@Entity
@DiscriminatorValue(CollectorMitigation.TYPE)
public class CollectorMitigation extends Mitigation {

  public static final String TYPE = "COLLECTOR";

  @Column(name = "mitigation_stix_id")
  @JsonProperty("mitigation_stix_id")
  @NotBlank
  private String stixId;

  @Queryable(searchable = true, sortable = true)
  @Column(name = "mitigation_external_id")
  @JsonProperty("mitigation_external_id")
  @NotBlank
  private String externalId;

  @Type(StringArrayType.class)
  @Column(name = "mitigation_log_sources", columnDefinition = "text[]")
  @JsonProperty("mitigation_log_sources")
  private String[] logSources = new String[0];

  @Column(name = "mitigation_threat_hunting_techniques", columnDefinition = "text")
  @JsonProperty("mitigation_threat_hunting_techniques")
  private String threatHuntingTechniques;

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "mitigations_attack_patterns",
      joinColumns = @JoinColumn(name = "mitigation_id"),
      inverseJoinColumns = @JoinColumn(name = "attack_pattern_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonProperty("mitigation_attack_patterns")
  private List<AttackPattern> attackPatterns = new ArrayList<>();
}

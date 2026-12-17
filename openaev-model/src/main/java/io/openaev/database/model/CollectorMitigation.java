package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.openaev.annotation.Queryable;
import io.openaev.helper.MultiIdListSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * A mitigation imported by a collector. Only the collector writes it, through the upsert; an action
 * finds it through the attack patterns they share.
 */
@Getter
@Setter
@Entity
@DiscriminatorValue(CollectorMitigation.TYPE)
public class CollectorMitigation extends Mitigation {

  public static final String TYPE = "COLLECTOR";

  @Queryable(searchable = true, sortable = true)
  @Column(name = "mitigation_external_id")
  @JsonProperty("mitigation_external_id")
  @NotBlank
  private String externalId;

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

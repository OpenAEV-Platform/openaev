package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.openaev.annotation.Queryable;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.helper.MultiIdListSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;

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

  public CollectorMitigation() {
    setAuthor(GuidanceAuthor.COLLECTOR);
  }

  @Queryable(searchable = true, sortable = true)
  @Column(name = "mitigation_external_id")
  @JsonProperty("mitigation_external_id")
  @NotBlank
  private String externalId;

  // The collector that imported it, by name or id.
  @Column(name = "mitigation_source")
  @JsonProperty("mitigation_source")
  private String source;

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.LAZY)
  @Fetch(FetchMode.SUBSELECT)
  @JoinTable(
      name = "mitigations_attack_patterns",
      joinColumns = @JoinColumn(name = "mitigation_id"),
      inverseJoinColumns = @JoinColumn(name = "attack_pattern_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonProperty("mitigation_attack_patterns")
  private List<AttackPattern> attackPatterns = new ArrayList<>();
}

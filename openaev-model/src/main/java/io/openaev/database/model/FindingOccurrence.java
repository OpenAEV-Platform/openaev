package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.annotation.Queryable;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Objects;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;

@Getter
@Setter
@Entity
@Table(name = "finding_occurrences")
public class FindingOccurrence implements Base {

  @Id
  @Column(name = "finding_occurrence_id")
  @JsonProperty("finding_occurrence_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @NotBlank
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "finding_occurrence_finding_id")
  @JsonIgnore
  @NotNull
  private Finding finding;

  // Nullable: the occurrence outlives a relaunch, which deletes its inject
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "finding_occurrence_inject_id")
  @JsonIgnore
  private Inject inject;

  @Queryable(filterable = true, sortable = true, label = "date")
  @Column(name = "finding_occurrence_date")
  @JsonProperty("finding_occurrence_date")
  @NotNull
  private Instant date;

  @Column(name = "finding_occurrence_field")
  @JsonProperty("finding_occurrence_field")
  private String field;

  // The source's own observation time, never later than the date; null for an active detection
  @Queryable(filterable = true, sortable = true, label = "observed at")
  @Column(name = "finding_occurrence_observed_at")
  @JsonProperty("finding_occurrence_observed_at")
  private Instant observedAt;

  @Queryable(filterable = true, label = "observation")
  @Enumerated(EnumType.STRING)
  @Column(name = "finding_occurrence_observation", nullable = false)
  @JsonProperty("finding_occurrence_observation")
  @NotNull
  private FindingObservation observation = FindingObservation.ACTIVE;

  // -- EXTERNAL SOURCE (#10469) --

  // The external tool that reported it (e.g. "Tenable via XTM One"); null for an inject's detection
  @Queryable(filterable = true, label = "source")
  @Column(name = "finding_occurrence_source")
  @JsonProperty("finding_occurrence_source")
  private String source;

  // The source's own key of the occurrence: an ingest is idempotent on the source and this key
  @Column(name = "finding_occurrence_external_id")
  @JsonProperty("finding_occurrence_external_id")
  private String externalId;

  // The platform that pushed it (xtm_one), so that platform skips what it authored
  @Queryable(filterable = true, label = "origin")
  @Column(name = "finding_occurrence_origin")
  @JsonProperty("finding_occurrence_origin")
  private String origin;

  // The run-as user of the push; null for an inject's detection
  @Column(name = "finding_occurrence_author_id")
  @JsonProperty("finding_occurrence_author_id")
  private String authorId;

  // When the source withdrew the occurrence; null while it stands
  @Column(name = "finding_occurrence_closed_at")
  @JsonProperty("finding_occurrence_closed_at")
  private Instant closedAt;

  /** An occurrence an external source pushed, not one an inject detected. */
  public boolean isExternal() {
    return externalId != null;
  }

  @Column(name = "finding_occurrence_created_at", nullable = false, updatable = false)
  @JsonProperty("finding_occurrence_created_at")
  @NotNull
  private Instant createdAt = now();

  @Override
  public boolean isListened() {
    return false;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof FindingOccurrence other)) return false;
    return id != null && id.equals(other.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }
}

package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.helper.MonoIdSerializer;
import io.openaev.helper.MultiIdListSerializer;
import io.openaev.helper.MultiIdSetSerializer;
import io.openaev.utils.SensitiveValueMaskingUtils;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import lombok.Data;
import lombok.Getter;
import org.apache.commons.lang3.NotImplementedException;
import org.hibernate.annotations.*;

@Data
@Entity
@Table(name = "findings")
@EntityListeners(ModelBaseListener.class)
public class Finding implements TenantBase {

  // findings is on multi-tenancy v2 (#6420 / #6421 / #6442).
  //
  // No Hibernate @Filter is declared: reads are scoped by TenantStatementInspector from
  // app.current_tenants, and a filter would add a second tenant predicate to the rewritten query.
  //
  // TenantBaseListener is KEPT for now, the same deliberate departure from the runbook that assets
  // took (#7844 removes it for both). It only stamps tenant_id on write and never filters a read,
  // so keeping it costs no isolation.
  //
  // It is redundant rather than load-bearing: the production create path,
  // FindingRecordingService, stamps the tenant of the transaction scope and refuses a scope that
  // names anything but one tenant. What #7844 still has to prepare is the test ground: test sites
  // persist a Finding straight through a repository, and neither FindingFixture nor FindingComposer
  // stamps a
  // tenant, so they all lean on this listener today.

  @Id
  @Column(name = "finding_id", updatable = false, nullable = false)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("finding_id")
  @NotBlank
  private String id;

  @Queryable(filterable = true, sortable = true, label = "finding type")
  @Column(name = "finding_type", updatable = false, nullable = false)
  @Enumerated(EnumType.STRING)
  @JsonProperty("finding_type")
  @NotNull
  protected ContractOutputType type;

  // The cleartext value. Deduplication, correlation and the attack path compare real values, so the
  // database keeps it. Users can never search, filter or sort on it, and it is never serialized: a
  // query on it would let a user confirm a secret the platform does not display (see ADR-017).
  @Column(name = "finding_value", nullable = false)
  @JsonIgnore
  @NotBlank
  protected String value;

  // The value as the platform displays it, masked by SensitiveValueMaskingUtils. Search, filters,
  // sorts, distinct grouping and notification triggers read this column instead of the cleartext,
  // under the same "finding_value" key the front end and saved filters already use.
  @Queryable(searchable = true, filterable = true, sortable = true)
  @Column(name = "finding_value_display")
  @JsonProperty("finding_value")
  private String valueDisplay;

  @Queryable(searchable = true, filterable = true, sortable = true)
  @Column(name = "finding_name")
  @JsonProperty("finding_name")
  protected String name;

  @Schema(implementation = String[].class)
  @ManyToMany(fetch = FetchType.LAZY)
  @Fetch(FetchMode.SUBSELECT)
  @JoinTable(
      name = "findings_tags",
      joinColumns = @JoinColumn(name = "finding_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonProperty("finding_tags")
  @Queryable(filterable = true, dynamicValues = true, path = "tags.id")
  private Set<Tag> tags = new HashSet<>();

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  // Every creator sets the tenant explicitly: the inject's tenant for a finding the inject produces
  private Tenant tenant;

  // -- IDENTITY --

  @Column(name = "finding_value_hash", updatable = false)
  @JsonIgnore
  private String valueHash;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "finding_location_id", updatable = false)
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("finding_location")
  private FindingLocation location;

  @Queryable(filterable = true, sortable = true, label = "first seen")
  @Column(name = "finding_first_seen")
  @JsonProperty("finding_first_seen")
  private Instant firstSeen;

  @Queryable(filterable = true, sortable = true, label = "last seen")
  @Column(name = "finding_last_seen")
  @JsonProperty("finding_last_seen")
  private Instant lastSeen;

  /** Active as soon as one occurrence is; passive when only third-party lookups reported it. */
  @Queryable(filterable = true, sortable = true, label = "observation")
  @Enumerated(EnumType.STRING)
  @Column(name = "finding_observation", nullable = false)
  @JsonProperty("finding_observation")
  @NotNull
  private FindingObservation observation = FindingObservation.ACTIVE;

  /**
   * The platform that created the finding through the external ingest (xtm_one), null when an
   * inject detected it first: the creator skips the finding_created events it authored.
   */
  @Queryable(filterable = true, label = "origin")
  @Column(name = "finding_origin")
  @JsonProperty("finding_origin")
  private String origin;

  // -- LIFECYCLE --

  /** Whether the finding is still reproduced: moved by detections and re-tests. */
  @Queryable(filterable = true, sortable = true, label = "status")
  @Enumerated(EnumType.STRING)
  @Column(name = "finding_status", nullable = false)
  @JsonProperty("finding_status")
  @NotNull
  private FindingStatus status = FindingStatus.OPEN;

  /** When a re-test last ended on this finding, reproduced or not. */
  @Column(name = "finding_last_tested")
  @JsonIgnore
  private Instant lastTested;

  /** The inject whose run set the current status (a detection or a re-test). */
  @Column(name = "finding_status_inject_id")
  @JsonIgnore
  private String statusInjectId;

  /** The re-test inject queued for this finding and not finished yet, null when none. */
  @Column(name = "finding_retest_inject_id")
  @JsonIgnore
  private String retestInjectId;

  // -- RELATION --

  @OneToMany(mappedBy = "finding", fetch = FetchType.LAZY)
  @Fetch(FetchMode.SUBSELECT)
  @JsonIgnore
  @Queryable(
      searchable = true,
      paths = {
        "occurrences.inject.title",
        "occurrences.inject.exercise.name",
        "occurrences.inject.exercise.scenario.name"
      })
  private List<FindingOccurrence> occurrences = new ArrayList<>();

  // -- AUDIT --

  @Queryable(filterable = true, sortable = true, label = "created at")
  @CreationTimestamp
  @Column(name = "finding_created_at", updatable = false, nullable = false)
  @JsonProperty("finding_created_at")
  @NotNull
  private Instant creationDate = now();

  @Queryable(filterable = true, sortable = true, label = "updated at")
  @UpdateTimestamp
  @Column(name = "finding_updated_at", nullable = false)
  @JsonProperty("finding_updated_at")
  @NotNull
  private Instant updateDate = now();

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.SIMULATION;

  // -- DISPLAYED VALUE --
  // finding_value_display is computed by SensitiveValueMaskingUtils.maskIfNeededFailClosed, like in
  // the backfill migration, so they all store exactly the same masked form.

  public void setType(final ContractOutputType type) {
    if (this.id != null && this.type != null && this.type != type) {
      throw new IllegalArgumentException("Finding type cannot be changed.");
    }
    this.type = type;
  }

  /**
   * The value as the platform displays it, always computed from the current type and value, so it
   * is right even before the finding is saved. The stored column only serves the SQL queries.
   */
  public String getValueDisplay() {
    return SensitiveValueMaskingUtils.maskIfNeededFailClosed(type, value);
  }

  // Stores the displayed value on every write, so search, filters, sorts and grouping, which run in
  // SQL, always match what getValueDisplay() returns.
  @PrePersist
  @PreUpdate
  void refreshValueDisplay() {
    this.valueDisplay = getValueDisplay();
  }

  @JsonProperty("finding_inject_id")
  @JsonSerialize(using = MultiIdListSerializer.class)
  @Schema(implementation = String[].class)
  @Queryable(filterable = true, dynamicValues = true, path = "occurrences.inject.id")
  public List<Inject> getInjects() {
    return occurrences.stream().map(FindingOccurrence::getInject).filter(Objects::nonNull).toList();
  }

  @JsonProperty("finding_sources")
  @JsonIgnore
  @Queryable(filterable = true, dynamicValues = true, path = "occurrences.inject.injector.id")
  public List<Injector> getInjectors() {
    return getInjects().stream()
        .map(Inject::getInjector)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  @JsonProperty("finding_field")
  @Queryable(searchable = true, filterable = true, path = "occurrences.field")
  public List<String> getFields() {
    return occurrences.stream()
        .map(FindingOccurrence::getField)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  @JsonProperty("finding_simulation")
  @JsonSerialize(using = MultiIdListSerializer.class)
  @Schema(implementation = String[].class)
  @Queryable(filterable = true, dynamicValues = true, path = "occurrences.inject.exercise.id")
  public List<Exercise> getSimulations() {
    return getInjects().stream().map(Inject::getExercise).filter(Objects::nonNull).toList();
  }

  @JsonProperty("finding_scenario")
  @JsonSerialize(using = MultiIdListSerializer.class)
  @Schema(implementation = String[].class)
  @Queryable(
      filterable = true,
      dynamicValues = true,
      path = "occurrences.inject.exercise.scenario.id")
  public List<Scenario> getScenarios() {
    return getSimulations().stream().map(Exercise::getScenario).filter(Objects::nonNull).toList();
  }

  // -- LOCATION --
  // Filter keys of the location: the list, the entity pages and the saved filters filter on them

  @JsonProperty("finding_asset")
  @JsonSerialize(using = MonoIdSerializer.class)
  @Schema(implementation = String.class)
  @Queryable(filterable = true, dynamicValues = true, path = "location.asset.id")
  public Asset getAsset() {
    return location == null ? null : location.getAsset();
  }

  @JsonProperty("finding_user")
  @JsonSerialize(using = MonoIdSerializer.class)
  @Schema(implementation = String.class)
  @Queryable(filterable = true, dynamicValues = true, path = "location.user.id")
  public User getUser() {
    return location == null ? null : location.getUser();
  }

  /** The teams of the user the finding is located on. */
  @JsonProperty("finding_teams")
  @JsonSerialize(using = MultiIdListSerializer.class)
  @Schema(implementation = String[].class)
  @Queryable(filterable = true, dynamicValues = true, path = "location.user.teams.id")
  public List<Team> getTeams() {
    User user = getUser();
    return user == null ? List.of() : user.getTeams();
  }

  /**
   * Declares the {@code finding_asset_groups} filter only: dynamic groups have no relation to read
   * here. Use {@link AssetGroupMembershipResolver}.
   */
  @JsonIgnore
  @JsonProperty("finding_asset_groups")
  @Queryable(filterable = true, dynamicValues = true, path = "location.asset.assetGroups.id")
  public Set<AssetGroup> getAssetGroups() {
    throw new NotImplementedException(
        "NOT AVAILABLE; this property exists for exposing a filter only.");
  }
}

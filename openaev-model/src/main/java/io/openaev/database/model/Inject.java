package io.openaev.database.model;

import static io.openaev.database.model.CollectExecutionStatus.COLLECTING;
import static io.openaev.database.specification.InjectSpecification.VALID_TESTABLE_TYPES;
import static java.time.Instant.now;
import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.converter.ContentConverter;
import io.openaev.helper.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.annotations.*;

@Setter
@Entity
@Table(name = "injects")
@EntityListeners(ModelBaseListener.class)
// injects is fully on v2 (statement inspector + can_access_tenant): every creator names the tenant
// of the parent row it attaches the inject to, and a create path that names none fails on the
// NOT NULL constraint of tenant_id.
@Slf4j
@Grantable(Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING)
public class Inject implements GrantableBase, Injection, TenantBase {

  public static final int SPEED_STANDARD = 1; // Standard speed define by the user.
  public static final String ID_COLUMN_NAME = "inject_id";
  public static final String ID_FIELD_NAME = "id";

  @Getter
  @Id
  @Column(name = ID_COLUMN_NAME)
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("inject_id")
  @NotBlank
  private String id;

  @Getter
  @Queryable(filterable = true, searchable = true, sortable = true)
  @Column(name = "inject_title")
  @JsonProperty("inject_title")
  @NotBlank
  private String title;

  @Getter
  @Column(name = "inject_description")
  @JsonProperty("inject_description")
  private String description;

  @Getter
  @Column(name = "inject_country")
  @JsonProperty("inject_country")
  private String country;

  @Getter
  @Column(name = "inject_city")
  @JsonProperty("inject_city")
  private String city;

  @Getter
  @Column(name = "inject_enabled")
  @JsonProperty("inject_enabled")
  private boolean enabled = true;

  /**
   * Whether the expectation-drift warning was dismissed for this inject (atomic testing whose
   * drifted expectations were customized on purpose). Persisted in database so the dismissal is
   * shared between users. Reset on realignment so a future drift surfaces the full warning again.
   */
  @Getter
  @Column(name = "inject_expectations_drift_dismissed")
  @JsonProperty("inject_expectations_drift_dismissed")
  private boolean expectationsDriftDismissed;

  @Getter
  @Column(name = "inject_trigger_now_date")
  @JsonProperty("inject_trigger_now_date")
  private Instant triggerNowDate;

  // Recurrence scheduling for atomic testings (mirrors Scenario recurrence). When set, a minutely
  // job relaunches the atomic testing on each occurrence between start and end.
  @Getter
  @Column(name = "inject_recurrence")
  @JsonProperty("inject_recurrence")
  private String recurrence; // cron expression

  @Getter
  @Column(name = "inject_recurrence_start")
  @JsonProperty("inject_recurrence_start")
  private Instant recurrenceStart;

  @Getter
  @Column(name = "inject_recurrence_end")
  @JsonProperty("inject_recurrence_end")
  private Instant recurrenceEnd;

  @Getter
  @Column(name = "inject_content")
  @Convert(converter = ContentConverter.class)
  @JsonProperty("inject_content")
  private ObjectNode content;

  // The ID the inject has in its catalogue package, the same in every version of it.
  @Getter
  @Column(name = "inject_catalog_id")
  @JsonIgnore
  private String catalogId;

  // On a simulation inject, the ID of the scenario inject it was copied from at launch. No foreign
  // key: the ID must survive the deletion of the scenario inject to keep two simulations
  // comparable.
  @Getter
  @Column(name = "inject_scenario_inject_id")
  @JsonIgnore
  private String scenarioInjectId;

  @Getter
  @Column(name = "inject_created_at")
  @JsonProperty("inject_created_at")
  @NotNull
  @CreationTimestamp
  private Instant createdAt = now();

  @Getter
  @Column(name = "inject_updated_at")
  @Queryable(filterable = true, sortable = true)
  @JsonProperty("inject_updated_at")
  @NotNull
  @UpdateTimestamp
  private Instant updatedAt = now();

  @Getter
  @Column(name = "inject_all_teams")
  @JsonProperty("inject_all_teams")
  private boolean allTeams;

  @Getter
  @ManyToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "inject_exercise")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_exercise")
  @Schema(implementation = String.class)
  private Exercise exercise;

  @Getter
  @ManyToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "inject_scenario")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_scenario")
  @Schema(implementation = String.class)
  private Scenario scenario;

  // No @Fetch(SUBSELECT) here: dependency rows are deleted/recreated during scenario deletion and
  // a subselect re-execution can resolve dependencies of already-removed injects. Collections stay
  // batched through hibernate.default_batch_fetch_size.
  @Getter
  @OneToMany(
      mappedBy = "compositeId.injectChildren",
      fetch = FetchType.EAGER,
      cascade = {CascadeType.MERGE, CascadeType.PERSIST})
  @JsonProperty("inject_depends_on")
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  private List<InjectDependency> dependsOn = new ArrayList<>();

  // UpdatedAt now used to sync with linked object
  public void setDependsOn(List<InjectDependency> dependsOn) {
    this.updatedAt = now();
    this.dependsOn = dependsOn;
  }

  @Getter
  @Column(name = "inject_depends_duration")
  @JsonProperty("inject_depends_duration")
  @NotNull
  @Min(value = 0L, message = "The value must be positive")
  @Queryable(sortable = true)
  private Long dependsDuration;

  // Per-inject execution threshold, in minutes: how long this inject, once sent, waits for its
  // result before it is finalized in timeout. Null falls back to the injector contract's default,
  // then to the platform setting inject_execution_threshold_minutes.
  @Getter
  @Column(name = "inject_execution_threshold_minutes")
  @JsonProperty("inject_execution_threshold_minutes")
  @Min(value = 1L, message = "The value must be between 1 and 1440")
  @Max(value = 1440L, message = "The value must be between 1 and 1440")
  @Schema(
      description =
          "Execution threshold of this inject in minutes (1 to 1440). Null uses the injector"
              + " contract's default, then the platform setting")
  private Integer executionThresholdMinutes;

  @ManyToOne(fetch = FetchType.EAGER)
  @JoinColumnsOrFormulas({
    @JoinColumnOrFormula(
        column =
            @JoinColumn(
                name = "inject_injector_contract",
                referencedColumnName = "injector_contract_id")),
    @JoinColumnOrFormula(
        formula = @JoinFormula(value = "tenant_id", referencedColumnName = "tenant_id"))
  })
  @JsonProperty("inject_injector_contract")
  @Queryable(filterable = true, dynamicValues = true, path = "injector.id")
  private InjectorContract injectorContract;

  @Getter
  // A connector can be uninstalled, so an inject may reference an injector row that no longer
  // resolves under the tenant filter. Degrade that to null instead of throwing at proxy init
  // (which otherwise fails audit serialization on every inject update via MonoIdSerializer).
  @NotFound(action = NotFoundAction.IGNORE)
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumnsOrFormulas({
    @JoinColumnOrFormula(
        column = @JoinColumn(name = "inject_injector", referencedColumnName = "injector_id")),
    @JoinColumnOrFormula(
        formula = @JoinFormula(value = "tenant_id", referencedColumnName = "tenant_id"))
  })
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_injector")
  @Schema(type = "string")
  private Injector injector;

  @Getter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_user")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonDeserialize(using = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_user")
  @Schema(implementation = String.class)
  private User user;

  /**
   * Root/atomic-testing injects only ({@code exercise == null && scenario == null}): the user who
   * last configured (created or updated) this atomic testing's recurrence. This is distinct from
   * {@link #user}, which tracks the last content editor and is re-stamped on every content save —
   * {@code scheduledBy} is stamped only by the recurrence-update endpoint. It is the actor {@link
   * #launchedBy} is resolved from when a scheduled relaunch fires with no live user present ({@code
   * AtomicTestingExecutionJob}). No deserializer on purpose: server-stamped only.
   */
  @Getter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_scheduled_by")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_scheduled_by")
  @Schema(implementation = String.class)
  private User scheduledBy;

  /**
   * Root/atomic-testing injects only ({@code exercise == null && scenario == null}): the actor
   * whose marking clearance this inject's dispatch is filtered against. Stamped at launch/relaunch
   * time — the live caller for a manual launch/relaunch, or the original inject's {@link
   * #scheduledBy} for a scheduled relaunch ({@code AtomicTestingExecutionJob}). A relaunch's
   * duplicate must overwrite this explicitly; it must never be copied forward from the inject being
   * replaced the way {@link #user} is. Scenario-linked injects resolve clearance via {@code
   * getExercise().getLaunchedBy()} instead and have no value here. No deserializer on purpose:
   * server-stamped only, never accepted from client JSON.
   */
  @Getter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_launched_by")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_launched_by")
  @Schema(implementation = String.class)
  private User launchedBy;

  // CascadeType.ALL is required here because inject status are embedded
  // Filter/sort on the execution status name (not the relation id), with the
  // enum values exposed to the UI so the filter is a picker instead of free text
  @OneToOne(mappedBy = "inject", cascade = CascadeType.ALL, orphanRemoval = true)
  @JsonProperty("inject_status")
  @Queryable(
      filterable = true,
      sortable = true,
      path = "status.name",
      refEnumClazz = ExecutionStatus.class)
  private InjectStatus status;

  @Column(name = "inject_collect_status", nullable = false)
  @Enumerated(EnumType.STRING)
  @JsonProperty("inject_collect_status")
  @Getter
  private CollectExecutionStatus collectExecutionStatus = COLLECTING;

  // UpdatedAt now used to sync with linked object
  public void setStatus(InjectStatus status) {
    this.updatedAt = now();
    this.status = status;
  }

  @Schema(implementation = String[].class)
  @Getter
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "injects_tags",
      joinColumns = @JoinColumn(name = "inject_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  @JsonSerialize(using = MultiIdSetSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_tags")
  @Queryable(filterable = true, dynamicValues = true)
  private Set<Tag> tags = new HashSet<>();

  // UpdatedAt now used to sync with linked object
  public void setTags(Set<Tag> tags) {
    this.updatedAt = now();
    this.tags = tags;
  }

  @Schema(implementation = String[].class)
  @Getter
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injects_teams",
      joinColumns = @JoinColumn(name = "inject_id"),
      inverseJoinColumns = @JoinColumn(name = "team_id"))
  @Fetch(FetchMode.SUBSELECT)
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_teams")
  @Queryable(filterable = true, dynamicValues = true, path = "teams.id")
  private List<Team> teams = new ArrayList<>();

  // UpdatedAt now used to sync with linked object
  public void setTeams(List<Team> teams) {
    this.updatedAt = now();
    this.teams = teams;
  }

  @Schema(implementation = String[].class)
  @Getter
  // Batch fetching instead of @Fetch(SUBSELECT): same Hibernate SubselectFetch bug as on
  // Inject.expectations, this time with Asset (a SINGLE_TABLE inheritance root) as the element
  // type.
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injects_assets",
      joinColumns = @JoinColumn(name = "inject_id"),
      inverseJoinColumns = @JoinColumn(name = "asset_id"))
  @BatchSize(size = 1000)
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_assets")
  @Queryable(filterable = true, dynamicValues = true, path = "assets.id")
  private List<Asset> assets = new ArrayList<>();

  // UpdatedAt now used to sync with linked object
  public void setAssets(List<Asset> assets) {
    this.updatedAt = now();
    this.assets = assets;
  }

  @Schema(implementation = String[].class)
  @Getter
  @ManyToMany(fetch = FetchType.EAGER)
  @JoinTable(
      name = "injects_asset_groups",
      joinColumns = @JoinColumn(name = "inject_id"),
      inverseJoinColumns = @JoinColumn(name = "asset_group_id"))
  @Fetch(FetchMode.SUBSELECT)
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_asset_groups")
  @Queryable(filterable = true, dynamicValues = true, path = "assetGroups.id")
  private List<AssetGroup> assetGroups = new ArrayList<>();

  // UpdatedAt now used to sync with linked object
  public void setAssetGroups(List<AssetGroup> assetGroups) {
    this.updatedAt = now();
    this.assetGroups = assetGroups;
  }

  @Schema(implementation = String[].class)
  @Getter
  // Batch fetching instead of @Fetch(SUBSELECT): same Hibernate SubselectFetch bug as on
  // Inject.expectations, this time with SecretReference (a SINGLE_TABLE inheritance root) as the
  // element type.
  @ManyToMany(fetch = FetchType.EAGER)
  @BatchSize(size = 1000)
  @JoinTable(
      name = "injects_secret_references",
      joinColumns = @JoinColumn(name = "inject_id"),
      inverseJoinColumns = @JoinColumn(name = "secret_reference_id"))
  @JsonSerialize(using = MultiIdListSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  @JsonProperty("inject_secret_references")
  @Queryable(filterable = true, dynamicValues = true, path = "secretReferences.id")
  private List<SecretReference> secretReferences = new ArrayList<>();

  public void setSecretReferences(List<SecretReference> secretReferences) {
    this.updatedAt = now();
    this.secretReferences = secretReferences;
  }

  // CascadeType.ALL is required here because of complex relationships
  @Schema(implementation = String[].class)
  @Getter
  @OneToMany(
      mappedBy = "inject",
      fetch = FetchType.EAGER,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  @JsonProperty("inject_documents")
  @JsonSerialize(using = MultiModelSerializer.class)
  // Not MonoIdDeserializerHelper: InjectDocument has a composite id and is serialized above as a
  // full object, so it needs a dedicated element deserializer to round-trip (chaining step data).
  @JsonDeserialize(contentUsing = InjectDocumentDeserializer.class)
  private List<InjectDocument> documents = new ArrayList<>();

  // CascadeType.ALL is required here because communications are embedded
  @Schema(implementation = String[].class)
  @Getter
  @OneToMany(
      mappedBy = "inject",
      fetch = FetchType.EAGER,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @Fetch(FetchMode.SUBSELECT)
  @JsonProperty("inject_communications")
  @JsonSerialize(using = MultiModelSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  private List<Communication> communications = new ArrayList<>();

  // CascadeType.ALL is required here because expectations are embedded
  // Batch fetching instead of @Fetch(SUBSELECT): subselect-fetching a collection of an inherited
  // entity (BaseInjectExpectation is a SINGLE_TABLE root) throws a null-collection assertion in
  // Hibernate's SubselectFetch on EntityManager.refresh(); no upstream ticket confirmed yet.
  @Schema(implementation = String[].class)
  @Getter
  @OneToMany(
      mappedBy = "inject",
      fetch = FetchType.EAGER,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @BatchSize(size = 1000)
  @JsonProperty("inject_expectations")
  @JsonSerialize(using = MultiModelSerializer.class)
  @JsonDeserialize(contentUsing = MonoIdDeserializerHelper.class)
  private List<BaseInjectExpectation> expectations = new ArrayList<>();

  @Getter
  @OneToOne(
      mappedBy = "inject",
      fetch = FetchType.LAZY,
      cascade = CascadeType.ALL,
      orphanRemoval = true)
  @JsonProperty("inject_authorisation")
  private InjectAuthorisation authorisation;

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  @Getter
  private Tenant tenant;

  @Getter @Setter @Transient private boolean isListened = true;

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.INJECT;

  @Getter
  @OneToMany
  @JoinColumn(
      name = "grant_resource",
      referencedColumnName = "inject_id",
      insertable = false,
      updatable = false)
  @SQLRestriction(
      "grant_resource_type = 'ATOMIC_TESTING'") // Must be present in Grant.GRANT_RESOURCE_TYPE
  @JsonIgnore
  private List<Grant> grants = new ArrayList<>();

  // region transient
  @Transient
  public String getHeader() {
    return ofNullable(this.getExercise()).map(Exercise::getHeader).orElse("");
  }

  @Transient
  public String getFooter() {
    return ofNullable(this.getExercise()).map(Exercise::getFooter).orElse("");
  }

  @JsonIgnore
  @Override
  public boolean isUserHasAccess(User user) {
    if (this.getExercise() != null) {
      return this.getExercise().isUserHasAccess(user);
    }
    if (this.getScenario() != null) {
      return this.getScenario().isUserHasAccess(user);
    }
    // For atomic testing, only admins or planners have access
    return user.isAdmin() || user.isPlanner();
  }

  @JsonIgnore
  public void clean() {
    this.setStatus(null); // note this does not delete the status record in the db
    this.setAuthorisation(null);
    this.communications.clear();
    this.expectations.clear();
    this.setTriggerNowDate(null);
    this.setCollectExecutionStatus(COLLECTING);
  }

  @JsonProperty("inject_users_number")
  public long getNumberOfTargetUsers() {
    if (this.getExercise() == null) {
      return 0L;
    }
    if (this.isAllTeams()) {
      return this.getExercise().usersNumber();
    }
    return getTeams().stream()
        .map(team -> team.getUsersNumberInExercise(getExercise().getId()))
        .reduce(Long::sum)
        .orElse(0L);
  }

  @JsonIgnore
  public Instant computeInjectDate(Instant source, int speed) {
    return InjectModelHelper.computeInjectDate(
        source, speed, getDependsDuration(), getExercise(), now());
  }

  /**
   * Deprecated; prefer using getDate(Instant) This is kept for serialisation purposes
   *
   * @return the execution date if applicable
   */
  @JsonProperty("inject_date")
  public Optional<Instant> getDate() {
    return this.getDate(now());
  }

  @JsonIgnore
  public Optional<Instant> getDate(Instant stableNowReference) {
    // If a trigger now was executed for this inject linked to an exercise, we ignore pauses and we
    // set inject inside of a range of execution
    if (getExercise() != null && triggerNowDate != null) {
      Optional<Instant> exerciseStartOpt = getExercise().getStart();
      if (exerciseStartOpt.isPresent()
          && (exerciseStartOpt.get().equals(triggerNowDate)
              || exerciseStartOpt.get().isBefore(triggerNowDate))) {
        return Optional.of(stableNowReference.minusSeconds(60));
      }
    }
    return InjectModelHelper.getDate(
        getExercise(), getScenario(), getDependsDuration(), stableNowReference);
  }

  @JsonIgnore
  public Inject getInject() {
    return this;
  }

  @JsonIgnore
  public boolean isNotExecuted() {
    return this.getStatus().isEmpty();
  }

  @JsonIgnore
  public boolean isPastInject() {
    Instant now = Instant.now();
    return this.getDate(now).map(date -> date.isBefore(now)).orElse(false);
  }

  @JsonIgnore
  public boolean isFutureInject() {
    Instant now = Instant.now();
    return this.getDate(now).map(date -> date.isAfter(now)).orElse(false);
  }

  // endregion

  public Optional<InjectorContract> getInjectorContract() {
    return Optional.ofNullable(this.injectorContract);
  }

  /**
   * The execution threshold in force for this inject, in minutes: its own override, else its
   * injector contract's default, else the platform value.
   *
   * @param platformThresholdMinutes the platform setting inject_execution_threshold_minutes
   */
  @JsonIgnore
  public int effectiveExecutionThresholdMinutes(int platformThresholdMinutes) {
    if (this.executionThresholdMinutes != null) {
      return this.executionThresholdMinutes;
    }
    return getInjectorContract()
        .map(InjectorContract::getExecutionThresholdMinutes)
        .orElse(platformThresholdMinutes);
  }

  public Optional<InjectStatus> getStatus() {
    return ofNullable(this.status);
  }

  public List<ArticleInjectExpectation> getUserExpectationsForArticle(User user, Article article) {
    return this.expectations.stream()
        .filter(ArticleInjectExpectation.class::isInstance)
        .map(ArticleInjectExpectation.class::cast)
        .filter(execution -> execution.getArticle().equals(article))
        .filter(
            execution ->
                execution.getUser()
                    != null) // We include only the expectations from players, because the
        // validation link is always from a player
        .filter(execution -> execution.getUser().equals(user))
        .toList();
  }

  @JsonProperty("inject_communications_number")
  public long getCommunicationsNumber() {
    return this.getCommunications().size();
  }

  @JsonProperty("inject_communications_not_ack_number")
  public long getCommunicationsNotAckNumber() {
    return this.getCommunications().stream()
        .filter(communication -> !communication.getAck())
        .count();
  }

  @JsonProperty("inject_sent_at")
  public Instant getSentAt() {
    return InjectModelHelper.getSentAt(this.getStatus());
  }

  @JsonProperty("inject_kill_chain_phases")
  @Queryable(
      filterable = true,
      dynamicValues = true,
      path = "injectorContract.attackPatterns.killChainPhases.id")
  public List<KillChainPhase> getKillChainPhases() {
    return getInjectorContract()
        .map(
            ic ->
                ic.getAttackPatterns().stream()
                    .flatMap(attackPattern -> attackPattern.getKillChainPhases().stream())
                    .distinct()
                    .collect(Collectors.toList()))
        .orElseGet(ArrayList::new);
  }

  @JsonProperty("inject_attack_patterns")
  @Queryable(filterable = true, dynamicValues = true, path = "injectorContract.attackPatterns.id")
  public List<AttackPattern> getAttackPatterns() {
    return getInjectorContract().map(InjectorContract::getAttackPatterns).orElseGet(ArrayList::new);
  }

  @JsonProperty("inject_type")
  // dynamicValues: the filter matches contract label text, so the UI offers an autocomplete of
  // injector contract labels instead of a free-text input.
  @Queryable(
      filterable = true,
      dynamicValues = true,
      path = "injectorContract.labels",
      clazz = Map.class)
  public String getType() {
    if (this.injector != null) {
      return this.injector.getType();
    }
    return getInjectorContract()
        .map(InjectorContract::getFirstInjector)
        .map(Injector::getType)
        .orElse(null);
  }

  @JsonIgnore
  @JsonProperty("inject_platforms")
  @Queryable(filterable = true, path = "injectorContract.platforms", clazz = String[].class)
  private Endpoint.PLATFORM_TYPE[] getPlatforms() {
    return getInjectorContract()
        .map(InjectorContract::getPlatforms)
        .orElse(new Endpoint.PLATFORM_TYPE[0]);
  }

  @JsonProperty("inject_contract_domains")
  @Queryable(
      filterable = true,
      path = "injectorContract.domains.id",
      dynamicValues = true,
      clazz = String[].class)
  private Set<Domain> getDomains() {
    return getInjectorContract().map(InjectorContract::getDomains).orElseGet(HashSet::new);
  }

  @JsonIgnore
  public boolean isAtomicTesting() {
    return this.exercise == null && this.scenario == null;
  }

  @JsonProperty("inject_testable")
  public boolean getInjectTestable() {
    return VALID_TESTABLE_TYPES.contains(this.getType());
  }

  @JsonIgnore
  public Optional<Payload> getPayload() {
    return Optional.ofNullable(
        this.getInjectorContract().isPresent()
            ? this.getInjectorContract().get().getPayload()
            : null);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || !Base.class.isAssignableFrom(o.getClass())) {
      return false;
    }
    Base base = (Base) o;
    if (base.getId() == null || this.getId() == null) {
      return false;
    }
    return id.equals(base.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }

  @JsonIgnore
  public String getParentResourceId() {
    return this.getScenario() != null
        ? this.getScenario().getId()
        : this.getExercise() != null ? this.getExercise().getId() : this.getId();
  }

  @JsonIgnore
  public ResourceType getParentResourceType() {
    return this.getScenario() != null
        ? ResourceType.SCENARIO
        : this.getExercise() != null ? ResourceType.SIMULATION : ResourceType.ATOMIC_TESTING;
  }

  @JsonIgnore
  @Override
  public String getPermissionResourceId() {
    return getParentResourceId();
  }

  @JsonIgnore
  @Override
  public ResourceType getPermissionResourceType() {
    return getParentResourceType();
  }
}

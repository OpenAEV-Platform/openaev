package io.openaev.database.model;

import static io.openaev.helper.InjectExpectationHelper.computeStatus;
import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.openaev.annotation.Queryable;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.formula.AssetGroupScoreFormula;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.persistence.CascadeType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.*;

@Getter
@Entity(name = "InjectExpectation")
@Table(name = "injects_expectations")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "inject_expectation_type", discriminatorType = DiscriminatorType.STRING)
@EntityListeners(ModelBaseListener.class)
public class BaseInjectExpectation implements Base, Cloneable {

  /**
   * Creates a shallow clone of this InjectExpectation with deep-copied collections.
   *
   * <p>The {@code results} collection is deep-copied to prevent shared mutable state. Technical
   * specific collections (signatures, traces, expected security platforms) are handled by {@link
   * TechnicalInjectExpectation#clone()}.
   *
   * @return a new InjectExpectation with copied results
   */
  @Override
  public BaseInjectExpectation clone() {
    try {
      BaseInjectExpectation clone = (BaseInjectExpectation) super.clone();
      clone.setId(null);
      clone.replaceResultsCollection();
      clone.setResults(cloneResults());
      return clone;
    } catch (CloneNotSupportedException e) {
      throw new AssertionError("Clone should be supported for Cloneable objects", e);
    }
  }

  /**
   * Creates a detached copy of this expectation for a read-only view.
   *
   * <p>Unlike {@link #clone()}, which seeds new rows from a template and therefore drops the id,
   * the copy keeps the id: the client acts on the real row through it. Its results list is its own,
   * so the view can be enriched without dirtying the managed entity. Never persist it: saving it
   * would overwrite the original row and, through orphan removal, delete its results.
   *
   * @return a detached copy carrying the id of this expectation
   */
  public BaseInjectExpectation copyForDisplay() {
    BaseInjectExpectation copy = this.clone();
    copy.setId(this.getId());
    return copy;
  }

  private void replaceResultsCollection() {
    this.results = new ArrayList<>();
  }

  private List<InjectExpectationResult> cloneResults() {
    if (this.results == null) return new ArrayList<>();
    return new ArrayList<>(this.results.stream().map(InjectExpectationResult::clone).toList());
  }

  public enum EXPECTATION_TYPE {
    ARTICLE,
    CHALLENGE,
    MANUAL,
    PREVENTION,
    DETECTION,
    LOGGING,
    VULNERABILITY;

    // Compile-time constants for @DiscriminatorValue (annotations require String constants)
    public static final String ARTICLE_VALUE = "ARTICLE";
    public static final String CHALLENGE_VALUE = "CHALLENGE";
    public static final String MANUAL_VALUE = "MANUAL";
    public static final String PREVENTION_VALUE = "PREVENTION";
    public static final String DETECTION_VALUE = "DETECTION";
    public static final String LOGGING_VALUE = "LOGGING";
    public static final String VULNERABILITY_VALUE = "VULNERABILITY";
  }

  public enum EXPECTATION_STATUS {
    FAILED,
    PENDING,
    PARTIAL,
    UNKNOWN,
    SUCCESS
  }

  @Queryable(filterable = true, label = "inject expectation type")
  @Column(name = "inject_expectation_type", insertable = false, updatable = false)
  @JsonProperty("inject_expectation_type")
  @Enumerated(EnumType.STRING)
  @Getter(AccessLevel.NONE)
  private EXPECTATION_TYPE type;

  /**
   * Returns the expectation type. When the entity has been read from the database, Hibernate
   * populates the field via the discriminator column. For newly created (not yet persisted)
   * instances the field is {@code null} because it is {@code insertable = false}; in that case we
   * derive the value from the {@link DiscriminatorValue} annotation present on the concrete
   * subclass, so callers always get a non-null result without relying on persistence.
   */
  public EXPECTATION_TYPE getType() {
    if (type != null) {
      return type;
    }
    DiscriminatorValue dv = this.getClass().getAnnotation(DiscriminatorValue.class);
    if (dv != null) {
      return EXPECTATION_TYPE.valueOf(dv.value());
    }
    return null;
  }

  // region basic
  @Id
  @NotBlank
  @Setter
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @Column(name = "inject_expectation_id")
  @JsonProperty("inject_expectation_id")
  private String id;

  @Setter
  @Column(name = "inject_expectation_name")
  @JsonProperty("inject_expectation_name")
  private String name;

  @Setter
  @Column(name = "inject_expectation_description")
  @JsonProperty("inject_expectation_description")
  private String description;

  // Batch fetching instead of @Fetch(SUBSELECT): same Hibernate SubselectFetch bug as on
  // Inject.expectations, this time with BaseInjectExpectation (a SINGLE_TABLE inheritance root)
  // as the collection owner rather than its element type.
  @OneToMany(
      mappedBy = "injectExpectation",
      cascade = CascadeType.ALL,
      fetch = FetchType.EAGER,
      orphanRemoval = true)
  @BatchSize(size = 1000)
  @JsonProperty("inject_expectation_results")
  private List<InjectExpectationResult> results = new ArrayList<>();

  public void addResult(InjectExpectationResult result) {
    result.setInjectExpectation(this);
    this.results.add(result);
    this.setUpdatedAt(now());
  }

  public void setResults(List<InjectExpectationResult> results) {
    this.clearResults();
    if (results == null) {
      return;
    }
    for (InjectExpectationResult result : results) {
      result.setInjectExpectation(this);
    }
    this.results.addAll(results);
  }

  public List<InjectExpectationResult> clearResults() {
    List<InjectExpectationResult> toRemove = new ArrayList<>(this.results);
    this.results.clear();
    this.setUpdatedAt(now());
    return toRemove;
  }

  public List<InjectExpectationResult> clearResultsFromSource(String sourceId) {
    List<InjectExpectationResult> toRemove =
        this.results.stream().filter(result -> sourceId.equals(result.getSourceId())).toList();
    this.results.removeAll(toRemove);
    this.setUpdatedAt(now());
    return toRemove;
  }

  @Setter
  @Column(name = "inject_expectation_score")
  @JsonProperty("inject_expectation_score")
  private Double score;

  // Asset group rows: rolled up from the tested assets the reader may see (marking filter)
  @JsonIgnore
  @Getter(AccessLevel.NONE)
  @Setter
  @Formula(AssetGroupScoreFormula.VISIBLE_SCORE)
  private Double visibleScore;

  /** The score the reader may see. */
  public Double getVisibleScore() {
    return score;
  }

  /** Only filled for an asset group row. */
  protected Double rolledUpScore() {
    return visibleScore;
  }

  @JsonProperty("inject_expectation_status")
  public EXPECTATION_STATUS getResponse() {
    return statusOf(this.getScore());
  }

  /** The status the reader may see. */
  @JsonIgnore
  public EXPECTATION_STATUS getVisibleResponse() {
    return statusOf(getVisibleScore());
  }

  private EXPECTATION_STATUS statusOf(Double scoreToRead) {
    EXPECTATION_STATUS status = computeStatus(scoreToRead, this.getExpectedScore());
    // Expired without any proof that a test completed on the target: neither vulnerable nor not
    // vulnerable, and no longer waiting for an answer
    if (status == EXPECTATION_STATUS.PENDING && isUntested()) {
      return EXPECTATION_STATUS.UNKNOWN;
    }
    return status;
  }

  /**
   * Prefix of the result line written on a technical expectation closed without any proof that a
   * test completed on its target (the inject never ran, ended in an execution error or timed out),
   * or whose payload ran too late to be observed. Such an expectation is untested: no score, status
   * {@link EXPECTATION_STATUS#UNKNOWN}, left out of the score aggregates, and re-scored by a later
   * answer. Kept in sync with the native queries of InjectExpectationRepository.
   */
  public static final String UNTESTED_RESULT_PREFIX = "Untested";

  public static final String UNTESTED_NEVER_RAN = UNTESTED_RESULT_PREFIX + ": never ran";
  public static final String UNTESTED_EXECUTION_ERROR =
      UNTESTED_RESULT_PREFIX + ": execution error";
  public static final String UNTESTED_TIMED_OUT = UNTESTED_RESULT_PREFIX + ": timed out";
  public static final String UNTESTED_RAN_TOO_LATE = UNTESTED_RESULT_PREFIX + ": ran too late";
  public static final String UNTESTED_NO_TARGET_TESTED =
      UNTESTED_RESULT_PREFIX + ": no target tested";

  /**
   * Time a security platform needs to report on a payload that started. A detection or prevention
   * expectation whose payload starts later than this before its expiration waits for that time,
   * then is untested, not failed. Capped at half the expiration time where it is applied, so that a
   * short window can still be scored.
   */
  public static final long COLLECTOR_LATENCY_MARGIN_SECONDS = 1200L;

  /** {@code true} when the result line is one of the untested lines. */
  public static boolean isUntestedResult(String result) {
    return result != null && result.startsWith(UNTESTED_RESULT_PREFIX);
  }

  /**
   * {@code true} when the expectation was closed as untested: it has no score and carries an
   * untested result line. A later answer scores it and clears this state.
   */
  @JsonIgnore
  public boolean isUntested() {
    return this.score == null
        && this.results != null
        && this.results.stream().anyMatch(r -> isUntestedResult(r.getResult()));
  }

  @Setter
  @Column(name = "inject_expectation_expected_score")
  @JsonProperty("inject_expectation_expected_score")
  @NotNull
  private Double expectedScore;

  /** Expiration time in seconds */
  @Setter
  @Column(name = "inject_expiration_time")
  @JsonProperty("inject_expiration_time")
  @NotNull
  private Long expirationTime;

  @Queryable(filterable = true, label = "created at")
  @Setter
  @Column(name = "inject_expectation_created_at")
  @JsonProperty("inject_expectation_created_at")
  @CreationTimestamp
  private Instant createdAt = now();

  @Queryable(filterable = true, label = "updated at")
  @Setter
  @Column(name = "inject_expectation_updated_at")
  @JsonProperty("inject_expectation_updated_at")
  @UpdateTimestamp
  private Instant updatedAt = now();

  @Setter
  @Column(name = "inject_expectation_group")
  @JsonProperty("inject_expectation_group")
  private boolean expectationGroup;

  /**
   * Optional display order of this expectation within its inject, ascending. Populated from the
   * injector contract (see the phishing action, which orders its human steps email {@literal ->}
   * link {@literal ->} submission) and used by the results UI to sort the chain timeline and the
   * per-type list deterministically. {@code null} means unordered (every expectation that does not
   * declare an order), and the UI falls back to name / id.
   */
  @Setter
  @Column(name = "inject_expectation_order")
  @JsonProperty("inject_expectation_order")
  private Integer order;

  // endregion

  // region contextual relations
  @Setter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "exercise_id")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_expectation_exercise")
  @Schema(implementation = String.class)
  private Exercise exercise;

  @Setter
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_id")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_expectation_inject")
  @Schema(implementation = String.class)
  private Inject inject;

  // endregion

  @Setter(AccessLevel.PROTECTED)
  @Transient
  private String successLabel = "Successful";

  @Setter(AccessLevel.PROTECTED)
  @Transient
  private String failureLabel = "Failed";

  /**
   * True when the collection window of this expectation is over: no collector, player or manual
   * validation can fulfil it anymore. Mirrors the SQL predicate used by the expectations expiration
   * manager ({@code created_at + expiration_time seconds < now()}).
   */
  @JsonIgnore
  public boolean isExpired() {
    return expirationTime != null
        && createdAt != null
        && createdAt.plusSeconds(expirationTime).isBefore(now());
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
    return id.equals(base.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }

  // Expectations are read through their simulation, or through their inject for an atomic
  // testing. getId() on a lazy proxy loads nothing.
  @JsonIgnore
  @Override
  public String getPermissionResourceId() {
    if (getExercise() != null) {
      return getExercise().getId();
    }
    return getInject() != null ? getInject().getId() : getId();
  }

  @JsonIgnore
  @Override
  public ResourceType getPermissionResourceType() {
    if (getExercise() != null) {
      return ResourceType.SIMULATION;
    }
    return getInject() != null ? ResourceType.ATOMIC_TESTING : getResourceType();
  }
}

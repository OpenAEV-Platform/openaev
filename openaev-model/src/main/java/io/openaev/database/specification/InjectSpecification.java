package io.openaev.database.specification;

import static io.openaev.database.model.ExerciseStatus.RUNNING;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.TableTopInjectExpectation;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowStatus;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import org.apache.commons.lang3.StringUtils;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

public class InjectSpecification {

  private InjectSpecification() {}

  // -- FROM PARENT --

  public static Specification<Inject> fromSimulation(String simulationId) {
    return (root, query, cb) -> cb.equal(root.get("exercise").get("id"), simulationId);
  }

  public static Specification<Inject> fromScenario(String scenarioId) {
    return (root, query, cb) -> cb.equal(root.get("scenario").get("id"), scenarioId);
  }

  /**
   * Get injects from a scenario or a simulation
   *
   * @param scenarioOrSimulationId the id of the scenario or the simulation
   * @return the constructed specification
   */
  public static Specification<Inject> fromScenarioOrSimulation(String scenarioOrSimulationId) {
    if (StringUtils.isBlank(scenarioOrSimulationId)) {
      // Return an empty specification
      return Specification.unrestricted();
    }
    return fromSimulation(scenarioOrSimulationId).or(fromScenario(scenarioOrSimulationId));
  }

  // -- STATUS --

  public static Specification<Inject> next() {
    return (root, query, cb) -> {
      Path<Object> exercisePath = root.get("exercise");
      return cb.and(
          cb.equal(root.get("enabled"), true), // isEnable
          cb.isNotNull(exercisePath.get("start")), // fromScheduled
          cb.isNull(root.join("status", JoinType.LEFT).get("name")) // notExecuted
          );
    };
  }

  public static Specification<Inject> executable() {
    return (root, query, cb) -> {
      Path<Object> exercisePath = root.get("exercise");
      return cb.and(
          // cb.notEqual(root.get("type"), ManualContract.TYPE),  // notManual
          cb.equal(root.get("enabled"), true), // isEnable
          cb.isNotNull(exercisePath.get("start")), // fromScheduled
          cb.equal(exercisePath.get("status"), RUNNING), // fromRunningExercise
          cb.isNull(root.join("status", JoinType.LEFT).get("name")) // notExecuted
          );
    };
  }

  /**
   * Coarse SQL predicate keeping only injects whose planned date can already be reached: the
   * exercise started at least {@code dependsDuration} seconds ago, or a trigger-now was requested.
   * Pauses only push the planned date later, so this is a safe superset of the exact in-memory
   * check ({@code isBeforeOrEqualsNow}) which must still be applied afterwards.
   *
   * <p>The reference is rounded up by one second on purpose: {@link Instant#getEpochSecond()}
   * truncates to whole seconds while {@code date_part('epoch', start)} is fractional. Without the
   * rounding {@code elapsedSeconds} could be under-counted by up to ~1s and wrongly exclude an
   * inject whose {@code dependsDuration} was just reached (it would never be loaded, so the
   * in-memory check could not re-include it). Over-counting by up to 1s only widens the candidate
   * set, which the exact check then prunes, so this stays a true superset.
   *
   * @param now the reference instant
   * @return the constructed specification
   */
  public static Specification<Inject> plannedDateReachable(Instant now) {
    return (root, query, cb) -> {
      Path<Object> exercisePath = root.get("exercise");
      Expression<Double> startEpochSeconds =
          cb.function(
              "date_part", Double.class, cb.literal("epoch"), exercisePath.<Instant>get("start"));
      Expression<Double> elapsedSeconds =
          cb.diff(cb.literal((double) (now.getEpochSecond() + 1)), startEpochSeconds);
      return cb.or(
          cb.isNotNull(root.get("triggerNowDate")),
          cb.lessThanOrEqualTo(root.get("dependsDuration").as(Double.class), elapsedSeconds));
    };
  }

  public static Specification<Inject> forAtomicTesting() {
    return Specification.<Inject>unrestricted()
        .and(isAtomicTesting())
        .and((root, query, cb) -> cb.equal(root.get("status").get("name"), ExecutionStatus.QUEUING))
        .and(
            (root, query, cb) ->
                cb.notEqual(root.get("status").get("name"), ExecutionStatus.PENDING));
  }

  /**
   * Pending injects sent long enough ago to be finalized in timeout.
   *
   * <p>The threshold of an inject is its own {@code inject_execution_threshold_minutes}, else its
   * injector contract's {@code injector_contract_execution_threshold_minutes}, else the platform
   * value given here. An inject without either override is selected past the platform value. An
   * inject with an override is selected once it is past the smallest threshold allowed (one
   * minute): the caller keeps it only past its own effective threshold ({@link
   * Inject#effectiveExecutionThresholdMinutes(int)}), as the override is not comparable in SQL
   * without a per-row interval. Overrides are rare, so the extra rows stay few.
   */
  public static Specification<Inject> pendingInjectWithThresholdMinutes(int thresholdMinutes) {
    return (root, query, cb) -> {
      Instant now = Instant.now();
      Instant thresholdInstant = now.minus(Duration.ofMinutes(thresholdMinutes));
      Instant smallestThresholdInstant = now.minus(Duration.ofMinutes(1));
      Join<Inject, InjectorContract> contract = root.join("injectorContract", JoinType.LEFT);
      Predicate hasOverride =
          cb.or(
              cb.isNotNull(root.get("executionThresholdMinutes")),
              cb.isNotNull(contract.get("executionThresholdMinutes")));
      Predicate pastThreshold =
          cb.or(
              cb.and(
                  cb.not(hasOverride),
                  cb.lessThan(root.get("status").get("trackingSentDate"), thresholdInstant)),
              cb.and(
                  hasOverride,
                  cb.lessThan(
                      root.get("status").get("trackingSentDate"), smallestThresholdInstant)));

      // Subquery: simulation IDs that have an active chaining workflow (status = RUN).
      // The time-based engine must never touch injects owned by the chaining engine.
      Subquery<String> chainingSimIds = query.subquery(String.class);
      Root<Workflow> wf = chainingSimIds.from(Workflow.class);
      chainingSimIds
          .select(wf.get("simulation").get("id"))
          .where(cb.equal(wf.get("status"), WorkflowStatus.RUN));

      return cb.and(
          cb.equal(root.get("status").get("name"), ExecutionStatus.PENDING),
          pastThreshold,
          cb.or(
              cb.isNull(root.get("exercise")),
              cb.not(root.get("exercise").get("id").in(chainingSimIds))));
    };
  }

  // -- CONTRACT --

  public static Specification<Inject> fromContract(@NotBlank final String contract) {
    return (root, query, cb) ->
        cb.equal(root.get("injectorContract").get("compositeId").get("id"), contract);
  }

  // -- TEST --

  public static final Set<String> VALID_TESTABLE_TYPES =
      new HashSet<>(Arrays.asList("openaev_email", "openaev_ovh_sms"));

  public static Specification<Inject> testable() {
    return (root, query, cb) -> {
      if (query != null) {
        query.distinct(true);
      }
      return root.join("injectorContract")
          .join("injectorLinks")
          .join("injector")
          .get("type")
          .in(VALID_TESTABLE_TYPES);
    };
  }

  public static Specification<Inject> isAtomicTesting() {
    return (root, query, cb) ->
        cb.and(cb.isNull(root.get("scenario")), cb.isNull(root.get("exercise")));
  }

  // -- TARGET SCOPES ("Injects played" sections of the detail pages) --
  //
  // Each targetsXxx specification matches injects that concern a given entity through BOTH the
  // configured targeting (join tables, resolvable before any execution) AND the execution
  // evidence left when the inject was played, which also covers targeting modes that cannot be
  // resolved with a SQL join, e.g. dynamic asset-group membership. The evidence is the persisted
  // expectations and, for an asset, the execution traces too: the injects of an asset can have no
  // expectation, so they can outnumber those behind its posture/expectation KPIs.

  /** EXISTS (SELECT 1 FROM injects i WHERE i.id = root.id AND targetIdPath(i) = targetId). */
  private static Predicate existsInjectTargeting(
      Root<Inject> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      Function<Root<Inject>, Expression<?>> targetIdPath,
      String targetId) {
    Subquery<Integer> sub = query.subquery(Integer.class);
    Root<Inject> inject = sub.from(Inject.class);
    sub.select(cb.literal(1))
        .where(
            cb.equal(inject.get("id"), root.get("id")),
            cb.equal(targetIdPath.apply(inject), targetId));
    return cb.exists(sub);
  }

  /** EXISTS an expectation of the given type linked to the root inject and the target entity. */
  private static <E extends BaseInjectExpectation> Predicate existsExpectationTargeting(
      Class<E> expectationType,
      Root<Inject> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      Function<Root<E>, Expression<?>> targetIdPath,
      String targetId) {
    Subquery<Integer> sub = query.subquery(Integer.class);
    Root<E> expectation = sub.from(expectationType);
    sub.select(cb.literal(1))
        .where(
            cb.equal(expectation.get("inject").get("id"), root.get("id")),
            cb.equal(targetIdPath.apply(expectation), targetId));
    return cb.exists(sub);
  }

  /**
   * The root inject is one of those that ran on the asset: they hold a COMPLETE trace on it with
   * one of the given statuses. Not correlated to the root, so it is read once per query from the
   * traces of the asset, not once per inject.
   */
  private static Predicate ranOnAsset(
      Root<Inject> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      Set<ExecutionTraceStatus> statuses,
      Function<Root<ExecutionTrace>, Predicate> tracesOfAsset) {
    Subquery<String> sub = query.subquery(String.class);
    Root<ExecutionTrace> trace = sub.from(ExecutionTrace.class);
    sub.select(trace.get("injectStatus").get("inject").get("id"))
        .where(
            // A literal, so that the planner can prove the predicate of the partial index
            cb.equal(trace.get("action"), cb.literal(ExecutionTraceAction.COMPLETE)),
            trace.get("status").in(statuses),
            tracesOfAsset.apply(trace));
    return root.get("id").in(sub);
  }

  /** An agentless trace naming the asset; {@code @>} is the operator the GIN index answers. */
  private static Predicate agentlessTraceNaming(
      Root<ExecutionTrace> trace, CriteriaBuilder cb, String assetId) {
    HibernateCriteriaBuilder hcb = (HibernateCriteriaBuilder) cb;
    return cb.and(
        cb.isNull(trace.get("agent").get("id")),
        cb.isTrue(
            hcb.sql(
                "(? @> cast(array[?] as text[]))",
                Boolean.class,
                trace.get("identifiers"),
                hcb.value(assetId))));
  }

  /**
   * Injects that concern a given asset: direct target ({@code injects_assets}), static member of a
   * targeted asset group, evidenced by a technical expectation persisted for this asset at
   * execution time, or evidenced by an execution trace that says the inject ran on this asset. The
   * last two cover dynamic asset-group membership as it was when the inject was played; only the
   * trace covers an inject without expectations.
   *
   * <p>A trace naming the asset does not prove by itself that the inject ran there. Only the
   * COMPLETE trace counts: it carries the outcome, and the trace retention keeps it. Its status
   * must be:
   *
   * <ul>
   *   <li>for an agent of the asset, a success ({@link ExecutionTraceStatus#SUCCESS_STATUSES});
   *   <li>for an asset named by an injector, conclusive ({@link
   *       ExecutionTraceStatus#CONCLUSIVE_STATUSES}): injectors also report WARNING for a target
   *       that gave no answer or was never scanned.
   * </ul>
   *
   * So an asset without agent, without clearance, with an inactive or overloaded agent, a failed
   * prerequisite, an error or a timeout is not evidence. The traces of an agent are deleted with
   * it.
   */
  public static Specification<Inject> targetsAsset(@NotBlank final String assetId) {
    return (root, query, cb) ->
        cb.or(
            existsInjectTargeting(root, query, cb, i -> i.join("assets").get("id"), assetId),
            existsInjectTargeting(
                root, query, cb, i -> i.join("assetGroups").join("assets").get("id"), assetId),
            existsExpectationTargeting(
                TechnicalInjectExpectation.class,
                root,
                query,
                cb,
                e -> e.get("asset").get("id"),
                assetId),
            ranOnAsset(
                root,
                query,
                cb,
                ExecutionTraceStatus.SUCCESS_STATUSES,
                t -> cb.equal(t.get("agent").get("asset").get("id"), assetId)),
            ranOnAsset(
                root,
                query,
                cb,
                ExecutionTraceStatus.CONCLUSIVE_STATUSES,
                t -> agentlessTraceNaming(t, cb, assetId)));
  }

  /**
   * Injects that concern a given asset group: direct target ({@code injects_asset_groups}) or
   * evidenced by a technical expectation persisted for this group at execution time.
   */
  public static Specification<Inject> targetsAssetGroup(@NotBlank final String assetGroupId) {
    return (root, query, cb) ->
        cb.or(
            existsInjectTargeting(
                root, query, cb, i -> i.join("assetGroups").get("id"), assetGroupId),
            existsExpectationTargeting(
                TechnicalInjectExpectation.class,
                root,
                query,
                cb,
                e -> e.get("assetGroup").get("id"),
                assetGroupId));
  }

  /**
   * Injects that concern a given team: direct target ({@code injects_teams}) or evidenced by a
   * table-top expectation (manual / article / challenge) persisted for this team.
   */
  public static Specification<Inject> targetsTeam(@NotBlank final String teamId) {
    return (root, query, cb) ->
        cb.or(
            existsInjectTargeting(root, query, cb, i -> i.join("teams").get("id"), teamId),
            existsExpectationTargeting(
                TableTopInjectExpectation.class,
                root,
                query,
                cb,
                e -> e.get("team").get("id"),
                teamId));
  }

  /**
   * Injects that concern a given player: targeted through one of the player's teams ({@code
   * injects_teams} x {@code users_teams}) or evidenced by a player-level table-top expectation.
   */
  public static Specification<Inject> targetsPlayer(@NotBlank final String userId) {
    return (root, query, cb) ->
        cb.or(
            existsInjectTargeting(
                root, query, cb, i -> i.join("teams").join("users").get("id"), userId),
            existsExpectationTargeting(
                TableTopInjectExpectation.class,
                root,
                query,
                cb,
                e -> e.get("user").get("id"),
                userId));
  }

  /**
   * Injects that concern a given organization: targeted through one of the organization's teams or
   * evidenced by a table-top expectation persisted for such a team.
   */
  public static Specification<Inject> targetsOrganization(@NotBlank final String organizationId) {
    return (root, query, cb) ->
        cb.or(
            existsInjectTargeting(
                root,
                query,
                cb,
                i -> i.join("teams").get("organization").get("id"),
                organizationId),
            existsExpectationTargeting(
                TableTopInjectExpectation.class,
                root,
                query,
                cb,
                e -> e.get("team").get("organization").get("id"),
                organizationId));
  }

  // -- RECURRENCE (atomic testing scheduling) --

  public static Specification<Inject> isRecurring() {
    return (root, query, cb) -> cb.isNotNull(root.get("recurrence"));
  }

  public static Specification<Inject> recurrenceStartDateBefore(@NotNull final Instant startDate) {
    return (root, query, cb) ->
        cb.or(
            cb.isNull(root.get("recurrenceStart")),
            cb.lessThanOrEqualTo(root.get("recurrenceStart"), startDate));
  }

  public static Specification<Inject> recurrenceStopDateAfter(@NotNull final Instant stopDate) {
    return (root, query, cb) ->
        cb.or(
            cb.isNull(root.get("recurrenceEnd")),
            cb.greaterThanOrEqualTo(root.get("recurrenceEnd"), stopDate));
  }

  /** Strictly matches recurrences with an end date at or before the given instant. */
  public static Specification<Inject> recurrenceStopDateBefore(@NotNull final Instant stopDate) {
    return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("recurrenceEnd"), stopDate);
  }

  /** Matches recurrences bounded by an end date (only those can ever become outdated). */
  public static Specification<Inject> hasRecurrenceEnd() {
    return (root, query, cb) -> cb.isNotNull(root.get("recurrenceEnd"));
  }
}

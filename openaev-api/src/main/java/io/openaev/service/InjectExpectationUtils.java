package io.openaev.service;

import static io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService.EXPIRED;
import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.*;
import static java.util.Optional.ofNullable;

import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import io.openaev.execution.ExecutableInject;
import io.openaev.expectation.*;
import io.openaev.model.inject.form.Expectation;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.ExpectationUtils;
import io.openaev.utils.StringUtils;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class InjectExpectationUtils {

  private InjectExpectationUtils() {}

  public static final double FAILED_SCORE_VALUE = 0.0;

  // -- VALIDATION --

  /**
   * Returns whether expectation initialization should run for the given executable inject.
   *
   * <p>Expectations are initialized for scheduled exercise injects, direct atomic testing runs and
   * chaining executions. Other direct runs are ignored.
   */
  public static boolean shouldInitializeExpectation(ExecutableInject executableInject) {
    boolean isAtomicTesting = executableInject.getInjection().getInject().isAtomicTesting();
    boolean isExerciseInject = !executableInject.isDirect();
    boolean isChainingExecution = executableInject.isChainingExecution();
    return isExerciseInject || isAtomicTesting || isChainingExecution;
  }

  /**
   * Validates that an expectation has meaningful data. An expectation without at least a name,
   * description, or positive score is considered empty/invalid and should not be persisted — see
   * OpenAEV-Platform/openaev#4891.
   */
  public static boolean isExpectationValid(BaseInjectExpectation expectation) {
    if (expectation == null) {
      return false;
    }
    return !StringUtils.isBlank(expectation.getName())
        || !StringUtils.isBlank(expectation.getDescription())
        || (expectation.getExpectedScore() != null && expectation.getExpectedScore() > 0);
  }

  // -- SCORE --

  public static double computeScore(
      @NotNull final BaseInjectExpectation expectation, final boolean success) {
    return success ? expectation.getExpectedScore() : FAILED_SCORE_VALUE;
  }

  // -- RULES OF ENGAGEMENT --
  public static double computeScore(@NotNull Double expectedScore, final boolean success) {
    return success ? expectedScore : FAILED_SCORE_VALUE;
  }

  /**
   * Guards a children-derived rollup score against clobbering a definitive direct VULNERABLE
   * verdict carried by the parent expectation's own results.
   *
   * <p>VULNERABILITY has an inverted signal polarity compared to detection/prevention: the
   * meaningful signal is a FAILURE (a scanner proved the target vulnerable), while a success ("Not
   * vulnerable") is merely the absence of a finding, so the worst vulnerable score wins.
   *
   * <p>A vulnerability leaf applies this rule to its own results: a finding settles it at once,
   * even while other sources are pending or after its expiration. Verdicts are written on the
   * leaves only, so a parent row carries a direct result only from legacy data (assessment
   * injectors such as Nuclei used to answer the asset / asset-group row itself): the rule keeps
   * such a proven vulnerable verdict from being overwritten by the children rollup.
   *
   * <p>Rows attributed to the expiration manager and rows expired to "Expired" are defaults, not
   * signals, and are ignored.
   *
   * @param expectation the parent expectation whose score is being recomputed from children, or the
   *     vulnerability leaf whose score is computed from its results
   * @param childrenScore the score derived from the children rollup, or from the leaf results
   * @return the score to persist: the worst direct vulnerable score when one exists, otherwise the
   *     children score
   */
  public static Double reconcileWithDirectVulnerableVerdict(
      @NotNull final BaseInjectExpectation expectation, @Nullable final Double childrenScore) {
    Double expectedScore = expectation.getExpectedScore();
    List<InjectExpectationResult> results = expectation.getResults();
    if (expectedScore == null || results == null || !VULNERABILITY.equals(expectation.getType())) {
      return childrenScore;
    }
    return results.stream()
        .filter(
            result ->
                !ExpectationsExpirationManagerConfig.COLLECTOR_ID.equals(result.getSourceId()))
        .filter(result -> !EXPIRED.equals(result.getResult()))
        .map(InjectExpectationResult::getScore)
        .filter(Objects::nonNull)
        .filter(score -> score < expectedScore)
        .reduce(Math::min)
        .orElse(childrenScore);
  }

  public static Double computeChildrenScore(
      boolean isGroupExpectation,
      @NotNull Double expectedScore,
      @NotNull final List<? extends BaseInjectExpectation> childrenExpectations) {
    return computeChildrenScoreFromScores(
        isGroupExpectation,
        expectedScore,
        childrenExpectations.stream().map(BaseInjectExpectation::getScore).toList());
  }

  /**
   * Same decision as {@link #computeChildrenScore}, from raw scores instead of entities: shared by
   * the entity read path and the raw-projection read path ({@link
   * #recomputeRawGroupScoreFromVisibleChildren}), which have no common supertype to share {@link
   * BaseInjectExpectation#getScore()} against.
   */
  public static Double computeChildrenScoreFromScores(
      boolean isGroupExpectation,
      @NotNull Double expectedScore,
      @NotNull final List<Double> childrenScores) {
    final boolean noExpectationScore =
        childrenScores.isEmpty() || childrenScores.stream().allMatch(Objects::isNull);
    final boolean allSuccess = scoresMatch(childrenScores, true, score -> score >= expectedScore);
    final boolean anySuccess = scoresMatch(childrenScores, false, score -> score >= expectedScore);
    final boolean allError = scoresMatch(childrenScores, true, score -> score < expectedScore);
    final boolean anyError = scoresMatch(childrenScores, false, score -> score < expectedScore);

    if (noExpectationScore) {
      return null;
    }

    Double score = null;

    if (isGroupExpectation) {
      if (anySuccess) {
        score = InjectExpectationUtils.computeScore(expectedScore, true);
      } else if (allError) {
        score = InjectExpectationUtils.computeScore(expectedScore, false);
      }
    } else {
      if (allSuccess) {
        score = InjectExpectationUtils.computeScore(expectedScore, true);
      } else if (anyError) {
        score = InjectExpectationUtils.computeScore(expectedScore, false);
      }
    }
    return score;
  }

  /**
   * {@code all = true}: every score matches {@code predicate} (empty list or any {@code null} score
   * fails it). {@code all = false}: at least one non-{@code null} score matches it.
   */
  private static boolean scoresMatch(
      final List<Double> scores, final boolean all, final Predicate<Double> predicate) {
    if (scores.isEmpty()) {
      return false;
    }
    return all
        ? scores.stream().allMatch(score -> score != null && predicate.test(score))
        : scores.stream().filter(Objects::nonNull).anyMatch(predicate);
  }

  // -- MARKING-AWARE READ-TIME RECOMPUTE --

  /**
   * Recomputes an asset-group expectation's score from only the asset-level children present in
   * {@code visibleChildren}. Marking clearance already excludes a restricted member's own
   * expectation row from a caller's read, but not the group row, whose stored score was rolled up
   * from every member at write time: a lower-clearance viewer fed the group's full child list would
   * get a verdict driven by a member they cannot see (see ADR-016, "Stored aggregates are not
   * filtered"). Feeding only the children the caller's own read already surfaced produces the
   * verdict those visible members justify instead.
   *
   * @param groupExpectation the group expectation whose displayed score is recomputed
   * @param visibleChildren the group's own-type asset-level children, already filtered by the
   *     caller's read to what marking clearance allows
   * @return a detached clone of {@code groupExpectation} carrying the recomputed score; never
   *     persisted
   */
  public static BaseInjectExpectation recomputeGroupScoreFromVisibleChildren(
      @NotNull final BaseInjectExpectation groupExpectation,
      @NotNull final List<TechnicalInjectExpectation> visibleChildren) {
    BaseInjectExpectation clone = groupExpectation.copyForDisplay();
    List<TechnicalInjectExpectation> testedChildren =
        visibleChildren.stream().filter(child -> !child.isUntested()).toList();
    if (testedChildren.isEmpty()) {
      clone.setScore(null);
      return clone;
    }
    Double score =
        computeChildrenScore(
            groupExpectation.isExpectationGroup(),
            groupExpectation.getExpectedScore(),
            testedChildren);
    clone.setScore(reconcileWithDirectVulnerableVerdict(groupExpectation, score));
    return clone;
  }

  /**
   * Batch variant of {@link #recomputeGroupScoreFromVisibleChildren}: groups {@code
   * childExpectations} by inject, asset group and type once, then recomputes every group
   * expectation of {@code groupExpectations} from its own bucket. A non-asset-level, agent-level or
   * groupless row in {@code childExpectations} is not a scoring input for any group and is dropped
   * from the grouping.
   *
   * @param groupExpectations the asset-group expectations to recompute
   * @param childExpectations candidate children of those groups (agent and asset levels, possibly
   *     spanning several injects/groups), already filtered by the caller's read to what marking
   *     clearance allows
   * @return one detached, recomputed clone per entry of {@code groupExpectations}, same order
   */
  public static List<BaseInjectExpectation> recomputeGroupScoresFromVisibleChildren(
      @NotNull final List<? extends BaseInjectExpectation> groupExpectations,
      @NotNull final List<? extends BaseInjectExpectation> childExpectations) {
    Map<GroupChildKey, List<TechnicalInjectExpectation>> childrenByGroup =
        childExpectations.stream()
            .filter(TechnicalInjectExpectation.class::isInstance)
            .map(TechnicalInjectExpectation.class::cast)
            .filter(ExpectationUtils::isAssetExpectation)
            .filter(child -> child.getAssetGroup() != null)
            .collect(Collectors.groupingBy(GroupChildKey::buildFromChild));
    return groupExpectations.stream()
        .map(
            group ->
                recomputeGroupScoreFromVisibleChildren(
                    group,
                    childrenByGroup.getOrDefault(GroupChildKey.buildFromGroup(group), List.of())))
        .toList();
  }

  private record GroupChildKey(
      String injectId, String assetGroupId, BaseInjectExpectation.EXPECTATION_TYPE type) {
    static GroupChildKey buildFromChild(TechnicalInjectExpectation child) {
      return new GroupChildKey(
          child.getInject().getId(), child.getAssetGroup().getId(), child.getType());
    }

    static GroupChildKey buildFromGroup(BaseInjectExpectation group) {
      String assetGroupId =
          group instanceof TechnicalInjectExpectation tech && tech.getAssetGroup() != null
              ? tech.getAssetGroup().getId()
              : null;
      return new GroupChildKey(group.getInject().getId(), assetGroupId, group.getType());
    }

    static GroupChildKey buildFromRawChild(RawInjectExpectationIndexing child) {
      return new GroupChildKey(
          child.getInject_id(),
          child.getAsset_group_id(),
          BaseInjectExpectation.EXPECTATION_TYPE.valueOf(child.getInject_expectation_type()));
    }

    static GroupChildKey buildFromRawGroup(RawInjectExpectationIndexing group) {
      return new GroupChildKey(
          group.getInject_id(),
          group.getAsset_group_id(),
          BaseInjectExpectation.EXPECTATION_TYPE.valueOf(group.getInject_expectation_type()));
    }
  }

  /**
   * Raw-projection counterpart of {@link #recomputeGroupScoreFromVisibleChildren}, for the
   * list-view global score built from {@code rawForComputeGlobalByExerciseIds} (see {@code
   * ExerciseService#setGlobalScore}): same marking-aware recompute, on the lightweight raw shape
   * instead of loaded entities. The projection carries no {@code results}, so neither the "untested
   * child" distinction nor a direct legacy vulnerable verdict (see {@link
   * #reconcileWithDirectVulnerableVerdict}) can be read back here; a {@code null}-score child
   * already contributes neither success nor failure to {@link #computeChildrenScoreFromScores}, so
   * this is a narrower, not an incorrect, recompute.
   *
   * @param groupExpectation the group expectation whose displayed score is recomputed
   * @param visibleChildren the group's own-type asset-level children, already filtered by the
   *     caller's read to what marking clearance allows
   * @return a view of {@code groupExpectation} carrying the recomputed score; every other property
   *     delegates to it unchanged
   */
  public static RawInjectExpectationIndexing recomputeRawGroupScoreFromVisibleChildren(
      @NotNull final RawInjectExpectationIndexing groupExpectation,
      @NotNull final List<RawInjectExpectationIndexing> visibleChildren) {
    List<Double> childScores =
        visibleChildren.stream()
            .map(RawInjectExpectationIndexing::getInject_expectation_score)
            .toList();
    Double score =
        computeChildrenScoreFromScores(
            Boolean.TRUE.equals(groupExpectation.getInject_expectation_group()),
            groupExpectation.getInject_expectation_expected_score(),
            childScores);
    return withOverriddenScore(groupExpectation, score);
  }

  /**
   * Batch variant of {@link #recomputeRawGroupScoreFromVisibleChildren}, see {@link
   * #recomputeGroupScoresFromVisibleChildren} for the grouping rationale.
   */
  public static List<RawInjectExpectationIndexing> recomputeRawGroupScoresFromVisibleChildren(
      @NotNull final List<RawInjectExpectationIndexing> groupExpectations,
      @NotNull final List<RawInjectExpectationIndexing> childExpectations) {
    Map<GroupChildKey, List<RawInjectExpectationIndexing>> childrenByGroup =
        childExpectations.stream()
            .filter(child -> child.getAsset_id() != null && child.getAgent_id() == null)
            .filter(child -> child.getAsset_group_id() != null)
            .collect(Collectors.groupingBy(GroupChildKey::buildFromRawChild));
    return groupExpectations.stream()
        .map(
            group ->
                recomputeRawGroupScoreFromVisibleChildren(
                    group,
                    childrenByGroup.getOrDefault(
                        GroupChildKey.buildFromRawGroup(group), List.of())))
        .toList();
  }

  /**
   * {@code RawInjectExpectationIndexing} is a read-only Spring Data projection interface with no
   * setter: a dynamic proxy overrides the one property this recompute changes and delegates every
   * other getter to {@code row} unchanged, instead of hand-writing a pass-through for each of its
   * declared methods.
   */
  private static RawInjectExpectationIndexing withOverriddenScore(
      final RawInjectExpectationIndexing row, final Double overrideScore) {
    return (RawInjectExpectationIndexing)
        Proxy.newProxyInstance(
            RawInjectExpectationIndexing.class.getClassLoader(),
            new Class<?>[] {RawInjectExpectationIndexing.class},
            (proxy, method, args) ->
                "getInject_expectation_score".equals(method.getName())
                    ? overrideScore
                    : method.invoke(row, args));
  }

  /**
   * Variant of {@link #recomputeGroupScoresFromVisibleChildren} for a scoring view mixing group and
   * non-group rows: recomputes only the asset-group rows of {@code expectationsForScoring} from
   * {@code candidateChildren} (a repository read or an inject's own loaded collection), passing
   * every other row through unchanged.
   */
  public static List<BaseInjectExpectation> recomputeGroupScoresFromChildren(
      @NotNull final List<BaseInjectExpectation> expectationsForScoring,
      @NotNull final List<? extends BaseInjectExpectation> candidateChildren) {
    Map<Boolean, List<BaseInjectExpectation>> partitioned =
        expectationsForScoring.stream()
            .collect(Collectors.partitioningBy(InjectExpectationUtils::isAssetGroupExpectation));
    List<BaseInjectExpectation> groupExpectations = partitioned.get(true);
    if (groupExpectations.isEmpty()) {
      return expectationsForScoring;
    }
    List<BaseInjectExpectation> recomputedGroups =
        recomputeGroupScoresFromVisibleChildren(groupExpectations, candidateChildren);
    return Stream.concat(partitioned.get(false).stream(), recomputedGroups.stream()).toList();
  }

  /** Gates {@link #recomputeGroupScoresFromChildren} behind {@link PreviewFeature#MARKING}. */
  public static List<BaseInjectExpectation> recomputeGroupScoresFromChildrenIfMarkingEnabled(
      @NotNull final PreviewFeatureService previewFeatureService,
      @NotNull final List<BaseInjectExpectation> expectationsForScoring,
      @NotNull final List<? extends BaseInjectExpectation> candidateChildren) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return expectationsForScoring;
    }
    return recomputeGroupScoresFromChildren(expectationsForScoring, candidateChildren);
  }

  public static boolean isAssetGroupExpectation(BaseInjectExpectation expectation) {
    return expectation instanceof TechnicalInjectExpectation tech
        && ExpectationUtils.isAssetGroupExpectation(tech);
  }

  /**
   * Raw-projection counterpart of {@link #recomputeGroupScoresFromChildren}, for a scoring view
   * built from {@link RawInjectExpectationIndexing} rows instead of loaded entities.
   */
  public static List<RawInjectExpectationIndexing> recomputeRawGroupScoresFromChildren(
      @NotNull final List<RawInjectExpectationIndexing> expectationsForScoring,
      @NotNull final List<RawInjectExpectationIndexing> candidateChildren) {
    Map<Boolean, List<RawInjectExpectationIndexing>> partitioned =
        expectationsForScoring.stream()
            .collect(Collectors.partitioningBy(InjectExpectationUtils::isRawAssetGroupExpectation));
    List<RawInjectExpectationIndexing> groupExpectations = partitioned.get(true);
    if (groupExpectations.isEmpty()) {
      return expectationsForScoring;
    }
    List<RawInjectExpectationIndexing> recomputedGroups =
        recomputeRawGroupScoresFromVisibleChildren(groupExpectations, candidateChildren);
    return Stream.concat(partitioned.get(false).stream(), recomputedGroups.stream()).toList();
  }

  /** Gates {@link #recomputeRawGroupScoresFromChildren} behind {@link PreviewFeature#MARKING}. */
  public static List<RawInjectExpectationIndexing>
      recomputeRawGroupScoresFromChildrenIfMarkingEnabled(
          @NotNull final PreviewFeatureService previewFeatureService,
          @NotNull final List<RawInjectExpectationIndexing> expectationsForScoring,
          @NotNull final List<RawInjectExpectationIndexing> candidateChildren) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return expectationsForScoring;
    }
    return recomputeRawGroupScoresFromChildren(expectationsForScoring, candidateChildren);
  }

  public static boolean isRawAssetGroupExpectation(RawInjectExpectationIndexing expectation) {
    return expectation.getAsset_group_id() != null
        && expectation.getAsset_id() == null
        && expectation.getAgent_id() == null;
  }

  // -- END MARKING-AWARE READ-TIME RECOMPUTE --

  /**
   * Retrieve all asset ids from a stream of inject expectations
   *
   * @param injectExpectations stream of inject expecations to extract
   * @return distinct asset ids list
   */
  public static Set<String> extractAssetIdsFromInjectExpectationsResults(
      @NotNull final Stream<BaseInjectExpectation> injectExpectations) {
    return injectExpectations
        .flatMap(expectation -> expectation.getResults().stream())
        .map(InjectExpectationResult::getSourceAssetId)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  public static void setCommonFields(
      @NotNull BaseInjectExpectation baseInjectExpectation,
      @NotNull Expectation formExpectation,
      @NotNull Exercise exercise,
      @NotNull Inject inject,
      @NotNull ExpectationPropertiesConfig expectationPropertiesConfig) {
    baseInjectExpectation.setExercise(exercise);
    baseInjectExpectation.setInject(inject);
    baseInjectExpectation.setExpectedScore(
        Objects.requireNonNullElse(formExpectation.getScore(), 100.0));
    baseInjectExpectation.setExpectationGroup(formExpectation.isExpectationGroup());
    baseInjectExpectation.setName(formExpectation.getName());
    baseInjectExpectation.setOrder(formExpectation.getOrder());
    baseInjectExpectation.setDescription(formExpectation.getDescription());
    baseInjectExpectation.setExpirationTime(
        ofNullable(formExpectation.getExpirationTime())
            .orElse(
                expectationPropertiesConfig.getExpirationTimeByType(formExpectation.getType())));
  }

  // -- EXPECTED SECURITY PLATFORMS --

  /**
   * Restricts the tenant's security-platform collectors to those matching an expectation's expected
   * platform types. When the expectation declares no expected type, every collector is kept (legacy
   * behaviour). Expected types that have no connected collector are logged so the misconfiguration
   * is visible instead of the expectation silently hanging until expiration.
   *
   * @param collectors all connected security-platform collectors of the tenant
   * @param expectedTypes the expectation's expected security platform types (may be null/empty)
   * @return the collectors expected to answer this expectation
   */
  public static List<Collector> filterCollectorsForExpectation(
      final List<Collector> collectors,
      final List<SecurityPlatform.SECURITY_PLATFORM_TYPE> expectedTypes) {
    if (expectedTypes == null || expectedTypes.isEmpty()) {
      return collectors;
    }
    List<Collector> matching =
        collectors.stream().filter(c -> isOnExpectedPlatform(c, expectedTypes)).toList();
    Set<SecurityPlatform.SECURITY_PLATFORM_TYPE> connectedTypes =
        collectors.stream()
            .map(Collector::getSecurityPlatform)
            .filter(Objects::nonNull)
            .map(SecurityPlatform::getSecurityPlatformType)
            .collect(Collectors.toSet());
    expectedTypes.stream()
        .filter(type -> !connectedTypes.contains(type))
        .forEach(
            type ->
                log.warn(
                    "Expectation expects security platform type {} but no connected collector of that type exists; it will only be finalized by the expiration manager",
                    type));
    return matching;
  }

  /**
   * @param collector the candidate collector
   * @param expectedTypes the expectation's expected security platform types (may be null/empty)
   * @return whether the collector is connected to one of the expected platform types; an
   *     expectation that expects no type accepts any platform
   */
  public static boolean isOnExpectedPlatform(
      final Collector collector,
      final List<SecurityPlatform.SECURITY_PLATFORM_TYPE> expectedTypes) {
    return expectedTypes == null
        || expectedTypes.isEmpty()
        || (collector.getSecurityPlatform() != null
            && expectedTypes.contains(collector.getSecurityPlatform().getSecurityPlatformType()));
  }

  /**
   * Keeps the collectors that answer the given expectation type: a pending result is only seeded
   * for a collector able to fill it. A collector that declared no type answers Detection and
   * Prevention only, so it is never awaited on a newer type such as Logging.
   *
   * @param collectors the candidate collectors
   * @param expectationType the type of the expectation being seeded
   * @return the collectors that declared (or, by default, answer) this type
   */
  public static List<Collector> filterCollectorsSupportingType(
      final List<Collector> collectors,
      final BaseInjectExpectation.EXPECTATION_TYPE expectationType) {
    return collectors.stream().filter(c -> c.supportsExpectationType(expectationType)).toList();
  }

  /**
   * Expiration ordering guarantee: when specific security platforms are expected, make sure the
   * expectation's expiration is long enough for the real collectors to answer first (at least two
   * of their poll cycles), so the expiration manager only ever acts as a fallback for genuinely
   * unanswered expectations.
   *
   * @param expectation the technical expectation being seeded
   * @param expectedCollectors the collectors expected to answer it
   */
  public static void applyExpirationOrderingGuarantee(
      final TechnicalInjectExpectation expectation, final List<Collector> expectedCollectors) {
    if (expectedCollectors.isEmpty()) {
      return;
    }
    long maxPeriodSeconds =
        expectedCollectors.stream().mapToLong(Collector::getPeriod).max().orElse(0L);
    long floor = maxPeriodSeconds * 2L;
    if (expectation.getExpirationTime() == null || expectation.getExpirationTime() < floor) {
      expectation.setExpirationTime(floor);
    }
  }
}

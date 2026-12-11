package io.openaev.utils;

import static java.util.Collections.emptyList;

import io.openaev.database.model.*;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.rest.inject.form.InjectExpectationResultsByAttackPattern;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.InjectExpectationUtils;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import io.openaev.utils.mapper.InjectExpectationMapper;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Component for computing and aggregating expectation results across exercises and scenarios.
 *
 * <p>Provides methods to calculate global expectation results, filter by security platform, and
 * group results by attack patterns. This component is essential for generating reports and
 * dashboards that show the overall effectiveness of security controls.
 *
 * @see ExpectationResultsByType
 * @see InjectExpectationMapper
 */
@RequiredArgsConstructor
@Component
public class ResultUtils {

  private final InjectExpectationRepository injectExpectationRepository;
  private final InjectExpectationMapper injectExpectationMapper;
  private final PreviewFeatureService previewFeatureService;
  private final InjectUtils injectUtils;

  /**
   * Computes global expectation results across all specified injects.
   *
   * <p>Aggregates expectation results by type (Prevention, Detection, Vulnerability, Human
   * Response) for the given set of inject IDs using optimized raw database queries.
   *
   * @param injectIds the set of inject IDs to compute results for
   * @return a list of aggregated results by expectation type, or empty list if no injects provided
   */
  public List<ExpectationResultsByType> computeGlobalExpectationResults(Set<String> injectIds) {
    if (injectIds == null || injectIds.isEmpty()) {
      return emptyList();
    }
    List<BaseInjectExpectation> expectations =
        injectExpectationRepository.forComputeGlobalByInjectIds(injectIds);
    return injectExpectationMapper.extractExpectationResultByTypes(
        injectIds, recomputeGroupScores(expectations));
  }

  private List<BaseInjectExpectation> recomputeGroupScores(
      List<BaseInjectExpectation> expectations) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)
        || expectations.stream().noneMatch(InjectExpectationUtils::isAssetGroupExpectation)) {
      return expectations;
    }
    List<BaseInjectExpectation> groupChildren =
        injectExpectationRepository.findAllAssetGroupChildrenByInjectIds(
            idsOf(expectations, expectation -> expectation.getInject().getId()));
    return InjectExpectationUtils.recomputeGroupScoresFromChildren(expectations, groupChildren);
  }

  /**
   * Same as {@link #recomputeGroupScores}, on the lightweight native-query projection ("raw")
   * instead of entities.
   */
  public List<RawInjectExpectationIndexing> recomputeRawGroupScores(
      List<RawInjectExpectationIndexing> expectations) {
    return recomputeRawGroupScores(
        expectations,
        () ->
            injectExpectationRepository.findAllRawAssetGroupChildrenByInjectIds(
                idsOf(expectations, RawInjectExpectationIndexing::getInject_id)));
  }

  /** Same as {@link #recomputeRawGroupScores(List)}, loading the children by exercise. */
  public List<RawInjectExpectationIndexing> recomputeRawGroupScoresByExercise(
      List<RawInjectExpectationIndexing> expectations) {
    return recomputeRawGroupScores(
        expectations,
        () ->
            injectExpectationRepository.findAllRawAssetGroupChildrenByExerciseIds(
                idsOf(expectations, RawInjectExpectationIndexing::getExercise_id)));
  }

  private List<RawInjectExpectationIndexing> recomputeRawGroupScores(
      List<RawInjectExpectationIndexing> expectations,
      Supplier<List<RawInjectExpectationIndexing>> groupChildrenLoader) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)
        || expectations.stream().noneMatch(InjectExpectationUtils::isRawAssetGroupExpectation)) {
      return expectations;
    }
    return InjectExpectationUtils.recomputeRawGroupScoresFromChildren(
        expectations, groupChildrenLoader.get());
  }

  private static <T> Set<String> idsOf(List<T> expectations, Function<T, String> injectId) {
    return expectations.stream().map(injectId).collect(Collectors.toSet());
  }

  /**
   * Gates {@link InjectExpectationUtils#recomputeGroupScoresFromChildren} behind {@link
   * PreviewFeature#MARKING}, for a caller that already holds the candidate children (no extra
   * repository round trip).
   */
  public List<BaseInjectExpectation> recomputeGroupScoresFromChildren(
      List<BaseInjectExpectation> expectationsForScoring,
      List<? extends BaseInjectExpectation> candidateChildren) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return expectationsForScoring;
    }
    return InjectExpectationUtils.recomputeGroupScoresFromChildren(
        expectationsForScoring, candidateChildren);
  }

  /**
   * Computes global expectation results filtered by a specific security platform.
   *
   * <p>Similar to {@link #computeGlobalExpectationResults(Set)} but filters expectation results to
   * only include those from the specified security platform. Results are cloned to avoid modifying
   * the original expectations, and scores are recalculated based on platform-specific results.
   *
   * @param injectIds the set of inject IDs to compute results for
   * @param securityPlatform the security platform to filter results by
   * @return a list of aggregated results filtered to the specified platform
   */
  public List<ExpectationResultsByType> computeGlobalExpectationResultsForPlatform(
      Set<String> injectIds, SecurityPlatform securityPlatform) {

    if (injectIds == null || injectIds.isEmpty()) {
      return emptyList();
    }

    List<BaseInjectExpectation> expectations =
        injectExpectationRepository.findAllForGlobalScoreByInjects(injectIds).stream()
            .map(BaseInjectExpectation::clone)
            .toList();
    expectations.forEach(
        exp -> {
          exp.setResults(
              exp.getResults().stream()
                  .filter(r -> r.getSourceId().equals(securityPlatform.getId()))
                  .toList());

          exp.setScore(
              exp.getResults().stream()
                  .max(Comparator.comparing(InjectExpectationResult::getScore))
                  .map(InjectExpectationResult::getScore)
                  .orElse(null));
        });

    return injectExpectationMapper.extractExpectationResultByTypes(injectIds, expectations);
  }

  /**
   * Computes inject expectation results grouped by attack pattern.
   *
   * <p>Organizes the expectations from the provided injects by their associated attack patterns.
   * Each inject may be linked to multiple attack patterns through its injector contract, resulting
   * in grouped results suitable for MITRE ATT&CK matrix visualization.
   *
   * @param injects the list of injects to process (must not be null)
   * @return a list of expectation results grouped by attack pattern
   */
  public List<InjectExpectationResultsByAttackPattern> computeInjectExpectationResults(
      @NotNull final List<Inject> injects) {

    Map<AttackPattern, List<Inject>> groupedByAttackPattern =
        injects.stream()
            .flatMap(
                inject ->
                    inject
                        .getInjectorContract()
                        .map(
                            contract ->
                                contract.getAttackPatterns().stream()
                                    .map(attackPattern -> Map.entry(attackPattern, inject)))
                        .orElseGet(Stream::empty))
            .collect(
                Collectors.groupingBy(
                    Map.Entry::getKey,
                    Collectors.mapping(Map.Entry::getValue, Collectors.toList())));

    // Only the injects that reach a result, each once (an inject can have several attack patterns)
    boolean markingEnabled = previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING);
    Map<String, List<BaseInjectExpectation>> scoringExpectationsByInjectId =
        groupedByAttackPattern.values().stream()
            .flatMap(List::stream)
            .distinct()
            .collect(
                Collectors.toMap(
                    Inject::getId, inject -> scoringExpectationsFor(inject, markingEnabled)));

    return groupedByAttackPattern.entrySet().stream()
        .map(
            entry ->
                injectExpectationMapper.toInjectExpectationResultsByAttackPattern(
                    entry.getKey(), entry.getValue(), scoringExpectationsByInjectId))
        .toList();
  }

  /**
   * Primary (top-level) expectations of {@code inject}, falling back to all of them when none match
   * (e.g. only agent-level expectations exist), marking-recomputed if their group rows need it.
   */
  private List<BaseInjectExpectation> scoringExpectationsFor(
      Inject inject, boolean markingEnabled) {
    List<BaseInjectExpectation> primary = injectUtils.getPrimaryExpectations(inject);
    List<BaseInjectExpectation> expectations =
        primary.isEmpty() ? new ArrayList<>(inject.getExpectations()) : primary;
    // inject.getExpectations() is lazy: only read it when a group row needs its children
    if (!markingEnabled
        || expectations.stream().noneMatch(InjectExpectationUtils::isAssetGroupExpectation)) {
      return expectations;
    }
    return InjectExpectationUtils.recomputeGroupScoresFromChildren(
        expectations, inject.getExpectations());
  }
}

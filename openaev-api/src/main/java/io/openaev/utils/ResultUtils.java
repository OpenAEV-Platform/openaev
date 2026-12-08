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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        injectIds, recomputeGroupScoresIfMarkingEnabled(injectIds, expectations));
  }

  /**
   * Overrides the stored score of every asset-group row among {@code expectations} with the score
   * recomputed from only the asset-level children the current marking clearance lets the caller
   * see: without this, a group's stored score - rolled up from every member at write time - would
   * still carry a restricted member's outcome into a global/scenario score a lower-clearance viewer
   * reads (see ADR-016, "Stored aggregates are not filtered"). A no-op when the marking preview
   * feature is off.
   */
  private List<BaseInjectExpectation> recomputeGroupScoresIfMarkingEnabled(
      Set<String> injectIds, List<BaseInjectExpectation> expectations) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return expectations;
    }
    Map<Boolean, List<BaseInjectExpectation>> partitioned =
        expectations.stream()
            .collect(Collectors.partitioningBy(ResultUtils::isAssetGroupExpectation));
    List<BaseInjectExpectation> groupExpectations = partitioned.get(true);
    if (groupExpectations.isEmpty()) {
      return expectations;
    }
    List<BaseInjectExpectation> groupChildren =
        injectExpectationRepository.findAllAssetGroupChildrenByInjectIds(injectIds);
    List<BaseInjectExpectation> recomputedGroups =
        InjectExpectationUtils.recomputeGroupScoresFromVisibleChildren(
            groupExpectations, groupChildren);
    return Stream.concat(partitioned.get(false).stream(), recomputedGroups.stream()).toList();
  }

  private static boolean isAssetGroupExpectation(BaseInjectExpectation expectation) {
    return expectation instanceof TechnicalInjectExpectation tech
        && ExpectationUtils.isAssetGroupExpectation(tech);
  }

  /**
   * Raw-projection counterpart of {@link #recomputeGroupScoresIfMarkingEnabled}, for a global score
   * built from a raw expectation projection ({@code rawForComputeGlobalByExerciseIds} in {@code
   * ExerciseService#setGlobalScore}, {@code rawForComputeGlobalByInjectIds} in {@code
   * InjectSearchService#fetchExpectations}): same marking-aware recompute, on the lightweight raw
   * shape instead of loaded entities. A no-op when the marking preview feature is off.
   */
  public List<RawInjectExpectationIndexing> recomputeRawGroupScoresIfMarkingEnabled(
      Set<String> injectIds, List<RawInjectExpectationIndexing> expectations) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return expectations;
    }
    Map<Boolean, List<RawInjectExpectationIndexing>> partitioned =
        expectations.stream()
            .collect(Collectors.partitioningBy(ResultUtils::isRawAssetGroupExpectation));
    List<RawInjectExpectationIndexing> groupExpectations = partitioned.get(true);
    if (groupExpectations.isEmpty()) {
      return expectations;
    }
    List<RawInjectExpectationIndexing> groupChildren =
        injectExpectationRepository.findAllRawAssetGroupChildrenByInjectIds(injectIds);
    List<RawInjectExpectationIndexing> recomputedGroups =
        InjectExpectationUtils.recomputeRawGroupScoresFromVisibleChildren(
            groupExpectations, groupChildren);
    return Stream.concat(partitioned.get(false).stream(), recomputedGroups.stream()).toList();
  }

  private static boolean isRawAssetGroupExpectation(RawInjectExpectationIndexing expectation) {
    return expectation.getAsset_group_id() != null
        && expectation.getAsset_id() == null
        && expectation.getAgent_id() == null;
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

    return groupedByAttackPattern.entrySet().stream()
        .map(
            entry ->
                injectExpectationMapper.toInjectExpectationResultsByAttackPattern(
                    entry.getKey(), entry.getValue()))
        .toList();
  }
}

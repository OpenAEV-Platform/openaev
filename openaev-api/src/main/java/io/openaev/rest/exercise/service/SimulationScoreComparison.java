package io.openaev.rest.exercise.service;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.expectation.ExpectationType;
import io.openaev.utils.InjectExpectationResultUtils;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import jakarta.validation.constraints.NotNull;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The results of two simulations of one scenario, on a scope where their percentages can be
 * compared.
 *
 * @param last the results of the most recent simulation, by type
 * @param previous the results of the simulation before it, by type
 * @param partialScopeSize how many injects the results cover, when they leave out some results of
 *     either simulation; empty when they cover everything both simulations measured
 */
public record SimulationScoreComparison(
    @NotNull Map<ExpectationType, ExpectationResultsByType> last,
    @NotNull Map<ExpectationType, ExpectationResultsByType> previous,
    @NotNull Optional<Integer> partialScopeSize) {

  // Human responses never count as a score degradation
  private static final Set<EXPECTATION_TYPE> COMPARED_TYPES =
      EnumSet.of(
          EXPECTATION_TYPE.PREVENTION,
          EXPECTATION_TYPE.DETECTION,
          EXPECTATION_TYPE.LOGGING,
          EXPECTATION_TYPE.VULNERABILITY);

  /** What one scenario inject measures for one type of expectation. */
  private record Measure(String scenarioInjectId, EXPECTATION_TYPE type) {}

  /** The expectations of a simulation, with the scenario inject each of its injects comes from. */
  public record SimulationExpectations(
      @NotNull Map<String, String> scenarioInjectIdByInjectId,
      @NotNull List<BaseInjectExpectation> expectations) {

    private List<BaseInjectExpectation> compared() {
      return expectations.stream().filter(e -> COMPARED_TYPES.contains(e.getType())).toList();
    }

    private Optional<Measure> measureOf(BaseInjectExpectation expectation) {
      return Optional.ofNullable(scenarioInjectIdByInjectId.get(expectation.getInject().getId()))
          .map(scenarioInjectId -> new Measure(scenarioInjectId, expectation.getType()));
    }

    /** The measures whose every expectation has a score: neither pending nor untested. */
    private Set<Measure> settledMeasures() {
      return compared().stream()
          .filter(e -> measureOf(e).isPresent())
          .collect(groupingBy(e -> measureOf(e).orElseThrow()))
          .entrySet()
          .stream()
          .filter(e -> e.getValue().stream().allMatch(x -> x.getVisibleScore() != null))
          .map(Map.Entry::getKey)
          .collect(Collectors.toSet());
    }

    private List<BaseInjectExpectation> on(Set<Measure> measures) {
      return compared().stream()
          .filter(e -> measureOf(e).filter(measures::contains).isPresent())
          .toList();
    }
  }

  /** Compares everything each simulation measured, whatever injects they played. */
  static SimulationScoreComparison onWholeSimulations(
      List<ExpectationResultsByType> last, List<ExpectationResultsByType> previous) {
    return new SimulationScoreComparison(byType(last), byType(previous), Optional.empty());
  }

  /**
   * Compares, for each type, only the injects that have a settled result in both simulations. Both
   * sides are empty when there is none.
   */
  static SimulationScoreComparison onCommonInjects(
      SimulationExpectations last, SimulationExpectations previous) {
    Set<Measure> common = new HashSet<>(last.settledMeasures());
    common.retainAll(previous.settledMeasures());

    List<BaseInjectExpectation> lastOnCommon = last.on(common);
    List<BaseInjectExpectation> previousOnCommon = previous.on(common);
    boolean partial =
        lastOnCommon.size() < last.compared().size()
            || previousOnCommon.size() < previous.compared().size();
    int injectCount = (int) common.stream().map(Measure::scenarioInjectId).distinct().count();

    return new SimulationScoreComparison(
        byType(resultsOf(lastOnCommon)),
        byType(resultsOf(previousOnCommon)),
        partial ? Optional.of(injectCount) : Optional.empty());
  }

  private static List<ExpectationResultsByType> resultsOf(
      List<BaseInjectExpectation> expectations) {
    return InjectExpectationResultUtils.getExpectationResultByTypes(
        expectations, InjectExpectationResultUtils::getScores);
  }

  private static Map<ExpectationType, ExpectationResultsByType> byType(
      List<ExpectationResultsByType> results) {
    return results.stream().collect(toMap(ExpectationResultsByType::type, Function.identity()));
  }
}

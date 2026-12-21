package io.openaev.service;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.repository.ExecutionTraceRepository;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.utils.ExecutionTraceUtils;
import io.openaev.utils.InjectStatusUtils;
import io.openaev.utils.InjectStatusUtils.TargetTrace;
import jakarta.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * The status of injects as their reader sees it (see {@link InjectStatusUtils#visibleStatus}).
 *
 * <p>Only while markings filter the agents ({@link StreamClearanceService#isFiltering()}): with the
 * MARKING preview feature off, every reader sees the stored status, with no query and no recompute.
 */
@Service
@RequiredArgsConstructor
public class InjectVisibleStatusService {

  /** What the status row of an inject stores. */
  public record StoredStatus(ExecutionStatus name, @Nullable Integer expectedAgentCount) {}

  private static final Set<ExecutionTraceAction> TARGET_ACTIONS =
      Set.of(ExecutionTraceAction.START, ExecutionTraceAction.COMPLETE);

  /**
   * The status of one inject as its reader sees it, and whether they get its global traces ({@link
   * InjectStatusUtils#showsGlobalTraces}).
   */
  public record VisibleStatus(ExecutionStatus status, boolean showsGlobalTraces) {}

  private final ExecutionTraceRepository executionTraceRepository;
  private final StreamClearanceService streamClearanceService;

  /**
   * The status of one inject, from the traces loaded in the reader's transaction, whose marking
   * scope hides the traces of the agents above the reader's clearance.
   */
  public VisibleStatus visibleStatus(InjectStatus status) {
    if (!streamClearanceService.isFiltering()) {
      return new VisibleStatus(status.getName(), true);
    }
    List<TargetTrace> visibleTraces =
        status.getTraces().stream()
            .filter(trace -> TARGET_ACTIONS.contains(trace.getAction()))
            .map(
                trace ->
                    new TargetTrace(
                        trace.getAction(), trace.getStatus(), ExecutionTraceUtils.targetId(trace)))
            .toList();
    ExecutionStatus visible =
        InjectStatusUtils.visibleStatus(
            status.getName(), status.getExpectedAgentCount(), visibleTraces);
    return new VisibleStatus(
        visible,
        InjectStatusUtils.showsGlobalTraces(
            visible,
            status.getExpectedAgentCount(),
            throughAgents(status.getInject()),
            visibleTraces));
  }

  /** The same, from the status row of each inject; an inject with no status has no entry. */
  public Map<String, ExecutionStatus> visibleStatuses(List<Inject> injects) {
    Map<String, StoredStatus> storedByInjectId = new HashMap<>();
    injects.forEach(
        inject ->
            inject
                .getStatus()
                .filter(status -> status.getName() != null)
                .ifPresent(
                    status ->
                        storedByInjectId.put(
                            inject.getId(),
                            new StoredStatus(status.getName(), status.getExpectedAgentCount()))));
    return visibleStatuses(storedByInjectId);
  }

  /** Whether the inject is dispatched to agents ({@code injector_contract_needs_executor}). */
  public static boolean throughAgents(Inject inject) {
    return inject
        .getInjectorContract()
        .map(contract -> Boolean.TRUE.equals(contract.getNeedsExecutor()))
        .orElse(false);
  }

  /**
   * Runs in the caller's transaction, whose marking scope hides the traces of the agents and assets
   * above the reader's clearance: one query for the START traces and one for the COMPLETE traces of
   * the closed injects dispatched to targets, none when there is no such inject or when markings
   * filter nothing.
   *
   * @param storedByInjectId the stored status of each inject
   * @return the status each inject shows the reader, by inject id
   */
  public Map<String, ExecutionStatus> visibleStatuses(Map<String, StoredStatus> storedByInjectId) {
    Map<String, ExecutionStatus> visible = new HashMap<>();
    storedByInjectId.forEach((injectId, stored) -> visible.put(injectId, stored.name()));
    if (!streamClearanceService.isFiltering()) {
      return visible;
    }
    Set<String> dependOnTheReader =
        storedByInjectId.entrySet().stream()
            .filter(
                entry ->
                    entry.getValue().name().isClosed()
                        && entry.getValue().expectedAgentCount() != null
                        && entry.getValue().expectedAgentCount() > 0)
            .map(Map.Entry::getKey)
            .collect(Collectors.toSet());
    if (dependOnTheReader.isEmpty()) {
      return visible;
    }
    Map<String, List<TargetTrace>> tracesByInjectId = targetTracesByInjectId(dependOnTheReader);
    dependOnTheReader.forEach(
        injectId -> {
          StoredStatus stored = storedByInjectId.get(injectId);
          visible.put(
              injectId,
              InjectStatusUtils.visibleStatus(
                  stored.name(),
                  stored.expectedAgentCount(),
                  tracesByInjectId.getOrDefault(injectId, List.of())));
        });
    return visible;
  }

  /**
   * The same as {@link #visibleStatuses(Map)}, with whether the reader gets each inject's global
   * traces. Runs in the caller's transaction. Traces are read only where they decide the answer:
   * the closed injects, and the injects not dispatched to agents that expect a target count.
   *
   * @param storedByInjectId the stored status of each inject
   * @param throughAgentInjectIds the injects dispatched to agents ({@link #throughAgents})
   * @return the status and the global traces visibility of each inject, by inject id
   */
  public Map<String, VisibleStatus> visibleStatusesWithGlobalTraces(
      Map<String, StoredStatus> storedByInjectId, Set<String> throughAgentInjectIds) {
    Map<String, VisibleStatus> visible = new HashMap<>();
    if (!streamClearanceService.isFiltering()) {
      storedByInjectId.forEach(
          (injectId, stored) -> visible.put(injectId, new VisibleStatus(stored.name(), true)));
      return visible;
    }
    Set<String> needTraces =
        storedByInjectId.entrySet().stream()
            .filter(
                entry ->
                    entry.getValue().expectedAgentCount() != null
                        && entry.getValue().expectedAgentCount() > 0
                        && (entry.getValue().name().isClosed()
                            || !throughAgentInjectIds.contains(entry.getKey())))
            .map(Map.Entry::getKey)
            .collect(Collectors.toSet());
    Map<String, List<TargetTrace>> tracesByInjectId = targetTracesByInjectId(needTraces);
    storedByInjectId.forEach(
        (injectId, stored) -> {
          List<TargetTrace> traces = tracesByInjectId.getOrDefault(injectId, List.of());
          boolean closedWithTargets =
              stored.name().isClosed()
                  && stored.expectedAgentCount() != null
                  && stored.expectedAgentCount() > 0;
          ExecutionStatus status =
              closedWithTargets
                  ? InjectStatusUtils.visibleStatus(
                      stored.name(), stored.expectedAgentCount(), traces)
                  : stored.name();
          visible.put(
              injectId,
              new VisibleStatus(
                  status,
                  InjectStatusUtils.showsGlobalTraces(
                      status,
                      stored.expectedAgentCount(),
                      throughAgentInjectIds.contains(injectId),
                      traces)));
        });
    return visible;
  }

  /** The START and COMPLETE traces of the given injects to targets, by inject id. */
  private Map<String, List<TargetTrace>> targetTracesByInjectId(Set<String> injectIds) {
    if (injectIds.isEmpty()) {
      return Map.of();
    }
    return Stream.concat(
            executionTraceRepository.findCompleteTracesByInjectIds(injectIds).stream(),
            executionTraceRepository.findStartTracesByInjectIds(injectIds).stream())
        .collect(
            groupingBy(
                row -> (String) row[0],
                mapping(
                    row ->
                        new TargetTrace(
                            (ExecutionTraceAction) row[1],
                            (ExecutionTraceStatus) row[2],
                            ExecutionTraceUtils.targetId(
                                (String) row[3],
                                (ExecutionTraceStatus) row[2],
                                row[4] == null ? List.of() : List.of((String[]) row[4]))),
                    toList())));
  }
}

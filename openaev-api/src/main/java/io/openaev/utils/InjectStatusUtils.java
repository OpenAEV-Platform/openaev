package io.openaev.utils;

import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceStatus;
import jakarta.annotation.Nullable;
import java.util.List;
import java.util.Objects;

public class InjectStatusUtils {

  private InjectStatusUtils() {}

  /**
   * Compute the global execution status from a list of COMPLETE traces (one per agent).
   *
   * <p>Filters out informational/non-actionable traces (AGENT_INACTIVE, ASSET_AGENTLESS, INFO). If
   * none is left, nothing was executed: ERROR.
   */
  public static ExecutionStatus computeStatus(List<ExecutionTrace> traces) {
    return computeStatusFromTraceStatuses(traces.stream().map(ExecutionTrace::getStatus).toList());
  }

  /** {@link #computeStatus} on the statuses of the COMPLETE traces. */
  public static ExecutionStatus computeStatusFromTraceStatuses(
      List<ExecutionTraceStatus> statuses) {
    List<ExecutionTraceStatus> activeStatuses =
        statuses.stream().filter(status -> !status.isNotCounted()).toList();

    if (activeStatuses.isEmpty()) {
      return ExecutionStatus.ERROR;
    }

    boolean hasError = false;
    boolean hasSuccess = false;

    for (ExecutionTraceStatus status : activeStatuses) {
      if (status.isError()) {
        hasError = true;
      } else if (status.isSuccess()) {
        hasSuccess = true;
      }
    }

    if (hasError && !hasSuccess) {
      return ExecutionStatus.ERROR;
    }
    if (hasSuccess && !hasError) {
      return ExecutionStatus.EXECUTED;
    }
    return ExecutionStatus.PARTIAL;
  }

  /**
   * A COMPLETE trace as the status rule needs it: its status, its agent (null for none), the
   * targets it names, and whether the platform wrote it for an asset sent to the injector ({@link
   * ExecutionTrace#SENT_TO_INJECTOR_MESSAGE}).
   */
  public record CompleteTrace(
      ExecutionTraceStatus status,
      @Nullable String agentId,
      List<String> identifiers,
      boolean sentToInjector) {

    public CompleteTrace(ExecutionTraceStatus status, @Nullable String agentId) {
      this(status, agentId, List.of(), false);
    }
  }

  /**
   * The status shown to a reader who may not see every target: the marking filter hides the traces
   * of an agent whose asset is above the reader's clearance, and the traces naming such an asset,
   * without saying it did.
   *
   * <p>The stored status is compared with what the reader sees of the targets the inject was
   * dispatched to, a count the marking filter does not hide. Through agents, each agent ends with
   * exactly one COMPLETE trace of its own (its result, a timeout, a clearance refusal or a dispatch
   * error). Through an injector, the platform writes one COMPLETE INFO trace per asset sent to it,
   * at dispatch, which names the asset and holds no result.
   *
   * <ul>
   *   <li>In flight, or dispatched to no target: the stored status, nothing can be hidden.
   *   <li>Exactly the dispatched targets visible: the stored status, as the admin sees it,
   *       including a status set without traces.
   *   <li>Through an injector, otherwise: {@link ExecutionStatus#NOT_VISIBLE}. The injector reports
   *       one verdict for all its targets, the hidden ones included, so there is no verdict of the
   *       visible targets to show.
   *   <li>Through agents, no counted trace visible: {@link ExecutionStatus#NOT_VISIBLE}, which
   *       tells nothing about the hidden agents.
   *   <li>Through agents, otherwise: recomputed from the visible COMPLETE traces, those with no
   *       agent included (the platform's own, which the marking filter never hides).
   * </ul>
   *
   * <p>No other shortcut returns the stored status: a COMPLETE trace of the platform can close an
   * inject whose stored verdict also counts hidden agents, and more visible agents than dispatched
   * ones means an agent reported without being dispatched, so the count no longer proves that none
   * is hidden.
   *
   * @param expectedTargetCount the targets the inject was dispatched to, agents or, through an
   *     injector, the assets sent to it; null when it was dispatched to none, or launched before
   *     the count existed and still in flight (the closed ones are backfilled by {@code
   *     V6_20261120120000000})
   * @param throughAgents whether the inject is dispatched to agents ({@code
   *     injector_contract_needs_executor}) rather than to an injector
   * @param visibleCompleteTraces the COMPLETE traces the reader can see
   */
  public static ExecutionStatus visibleStatus(
      ExecutionStatus stored,
      @Nullable Integer expectedTargetCount,
      boolean throughAgents,
      List<CompleteTrace> visibleCompleteTraces) {
    if (!stored.isClosed() || expectedTargetCount == null || expectedTargetCount == 0) {
      return stored;
    }
    if (!throughAgents) {
      return missesInjectorTarget(expectedTargetCount, false, visibleCompleteTraces)
          ? ExecutionStatus.NOT_VISIBLE
          : stored;
    }
    long visibleAgents =
        visibleCompleteTraces.stream()
            .map(CompleteTrace::agentId)
            .filter(Objects::nonNull)
            .distinct()
            .count();
    if (visibleAgents == expectedTargetCount) {
      return stored;
    }
    List<ExecutionTraceStatus> visibleStatuses =
        visibleCompleteTraces.stream().map(CompleteTrace::status).toList();
    if (visibleStatuses.stream().allMatch(ExecutionTraceStatus::isNotCounted)) {
      return ExecutionStatus.NOT_VISIBLE;
    }
    return computeStatusFromTraceStatuses(visibleStatuses);
  }

  /**
   * Whether the reader gets the inject's global traces: not when shown {@link
   * ExecutionStatus#NOT_VISIBLE}, nor when they miss an asset the inject was sent to through an
   * injector, in flight too. An injector's global traces hold its output for every target, the
   * hidden ones included, from the start of the run.
   *
   * @param visibleStatus what {@link #visibleStatus} shows the reader
   */
  public static boolean showsGlobalTraces(
      ExecutionStatus visibleStatus,
      @Nullable Integer expectedTargetCount,
      boolean throughAgents,
      List<CompleteTrace> visibleCompleteTraces) {
    return visibleStatus != ExecutionStatus.NOT_VISIBLE
        && !missesInjectorTarget(expectedTargetCount, throughAgents, visibleCompleteTraces);
  }

  private static boolean missesInjectorTarget(
      @Nullable Integer expectedTargetCount,
      boolean throughAgents,
      List<CompleteTrace> visibleCompleteTraces) {
    return !throughAgents
        && expectedTargetCount != null
        && expectedTargetCount > 0
        && visibleAssets(visibleCompleteTraces) != expectedTargetCount;
  }

  /**
   * The assets named by the platform's INFO trace for each asset sent to the injector. The traces
   * an injector reports, whatever they name (users, teams, AI targets), and the traces of the
   * assets refused to the launcher are left out.
   */
  private static long visibleAssets(List<CompleteTrace> visibleCompleteTraces) {
    return visibleCompleteTraces.stream()
        .filter(
            trace ->
                trace.sentToInjector()
                    && trace.agentId() == null
                    && trace.status() == ExecutionTraceStatus.INFO)
        .flatMap(trace -> trace.identifiers().stream())
        .distinct()
        .count();
  }
}

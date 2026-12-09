package io.openaev.utils;

import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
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
   * A START or COMPLETE trace the reader can see, reduced to what the status rule needs.
   *
   * @param targetId the agent or asset it reports on ({@link ExecutionTraceUtils#targetId}), null
   *     for a global trace
   */
  public record TargetTrace(
      ExecutionTraceAction action, ExecutionTraceStatus status, @Nullable String targetId) {

    public TargetTrace(ExecutionTraceStatus status, @Nullable String targetId) {
      this(ExecutionTraceAction.COMPLETE, status, targetId);
    }
  }

  /**
   * The status shown to a reader who may not see every target, agent or asset sent to an injector:
   * the stored one when they see them all, NOT_VISIBLE when they see no counted result of a target,
   * else the status of the targets they see. A global COMPLETE may cover the hidden targets, so a
   * reader missing one never gets it.
   *
   * @param expectedTargetCount the targets the inject was dispatched to; null when none
   */
  public static ExecutionStatus visibleStatus(
      ExecutionStatus stored,
      @Nullable Integer expectedTargetCount,
      List<TargetTrace> visibleTraces) {
    if (!stored.isClosed() || expectedTargetCount == null || expectedTargetCount == 0) {
      return stored;
    }
    if (visibleTargets(visibleTraces) == expectedTargetCount) {
      return stored;
    }
    List<ExecutionTraceStatus> visibleStatuses =
        visibleTraces.stream()
            .filter(
                trace ->
                    trace.action() == ExecutionTraceAction.COMPLETE && trace.targetId() != null)
            .map(TargetTrace::status)
            .toList();
    if (visibleStatuses.stream().allMatch(ExecutionTraceStatus::isNotCounted)) {
      return ExecutionStatus.NOT_VISIBLE;
    }
    return computeStatusFromTraceStatuses(visibleStatuses);
  }

  /**
   * Whether the reader gets the inject's global traces. An injector's ones hold its output for
   * every target from the start of the run, so they need every target, in flight too.
   */
  public static boolean showsGlobalTraces(
      ExecutionStatus visibleStatus,
      @Nullable Integer expectedTargetCount,
      boolean throughAgents,
      List<TargetTrace> visibleTraces) {
    return visibleStatus != ExecutionStatus.NOT_VISIBLE
        && (throughAgents
            || expectedTargetCount == null
            || visibleTargets(visibleTraces) >= expectedTargetCount);
  }

  private static long visibleTargets(List<TargetTrace> visibleTraces) {
    return visibleTraces.stream()
        .map(TargetTrace::targetId)
        .filter(Objects::nonNull)
        .distinct()
        .count();
  }
}

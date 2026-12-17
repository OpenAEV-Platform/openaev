package io.openaev.service.finding;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingLocation;
import jakarta.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What a finished inject proves about each asset it ran on: whether the run observed the asset, so
 * that not detecting a finding there means the finding is gone.
 *
 * <p>An inject's final status is not that proof. {@link ExecutionTraceStatus#WARNING} counts as a
 * success, so a scan whose target gave no answer at all (every probe dropped) ends {@link
 * ExecutionStatus#EXECUTED} like a scan that saw the port closed. The proof is read per asset, from
 * the traces scoped to it:
 *
 * <ul>
 *   <li>an injector trace scoped to the asset through {@code execution_context_identifiers}: the
 *       batch network injectors (nmap, nuclei, netexec, {@code injector_common.outcomes}) send
 *       {@link ExecutionTraceStatus#EXECUTED} when the host answered and {@link
 *       ExecutionTraceStatus#WARNING} when it gave no response or was not scanned;
 *   <li>the COMPLETE trace of an agent of the asset.
 * </ul>
 *
 * An asset is conclusive when one of its counted traces is a plain execution ({@link
 * #CONCLUSIVE_STATUSES}) and none is an error. An asset without a scoped trace, in a run that
 * scoped traces to other assets, was not reported on: inconclusive. A run that scoped no trace at
 * all falls back to its global COMPLETE traces, conclusive only when all of them are plain
 * executions. In every case a run that did not end in success proves nothing.
 */
public final class ScanEvidence {

  /** Trace statuses that say the target was reached and answered. WARNING is not one of them. */
  static final Set<ExecutionTraceStatus> CONCLUSIVE_STATUSES =
      Set.of(ExecutionTraceStatus.EXECUTED, ExecutionTraceStatus.EXECUTED_WITH_CLEANUP_FAILURE);

  private final boolean succeeded;
  private final boolean globalConclusive;
  private final Set<String> reportedAssetIds;
  private final Set<String> conclusiveAssetIds;

  private ScanEvidence(
      boolean succeeded,
      boolean globalConclusive,
      Set<String> reportedAssetIds,
      Set<String> conclusiveAssetIds) {
    this.succeeded = succeeded;
    this.globalConclusive = globalConclusive;
    this.reportedAssetIds = Set.copyOf(reportedAssetIds);
    this.conclusiveAssetIds = Set.copyOf(conclusiveAssetIds);
  }

  /**
   * @param finalStatus the status the inject reached, null when unknown
   * @param traces every trace of the inject
   */
  public static ScanEvidence of(
      @Nullable final ExecutionStatus finalStatus, final List<ExecutionTrace> traces) {
    boolean succeeded = finalStatus != null && finalStatus.isSuccess();
    Set<String> reported = new HashSet<>();
    Set<String> answered = new HashSet<>();
    Set<String> failed = new HashSet<>();
    boolean anyGlobalComplete = false;
    boolean globalAllConclusive = true;
    for (ExecutionTrace trace : traces) {
      ExecutionTraceStatus status = trace.getStatus();
      if (status == null || status.isNotCounted()) {
        continue;
      }
      List<String> assetIds = scopedAssetIds(trace);
      if (assetIds.isEmpty()) {
        if (ExecutionTraceAction.COMPLETE.equals(trace.getAction())) {
          anyGlobalComplete = true;
          globalAllConclusive &= CONCLUSIVE_STATUSES.contains(status);
        }
        continue;
      }
      reported.addAll(assetIds);
      if (CONCLUSIVE_STATUSES.contains(status)) {
        answered.addAll(assetIds);
      } else if (status.isError()) {
        failed.addAll(assetIds);
      }
    }
    answered.removeAll(failed);
    boolean globalConclusive;
    if (anyGlobalComplete) {
      globalConclusive = globalAllConclusive;
    } else {
      globalConclusive = !reported.isEmpty() && answered.containsAll(reported);
    }
    return new ScanEvidence(succeeded, globalConclusive, reported, answered);
  }

  /**
   * The assets a trace is about: the asset of its agent for an agent's COMPLETE trace (its other
   * traces are steps, the COMPLETE one carries the outcome), else its context identifiers.
   */
  private static List<String> scopedAssetIds(ExecutionTrace trace) {
    Agent agent = trace.getAgent();
    if (agent != null) {
      Asset asset = agent.getAsset();
      if (asset == null || !ExecutionTraceAction.COMPLETE.equals(trace.getAction())) {
        return List.of();
      }
      return List.of(asset.getId());
    }
    return trace.getIdentifiers();
  }

  /** Whether the run observed this asset. */
  public boolean observed(final String assetId) {
    if (!succeeded) {
      return false;
    }
    if (reportedAssetIds.contains(assetId)) {
      return conclusiveAssetIds.contains(assetId);
    }
    return reportedAssetIds.isEmpty() && globalConclusive;
  }

  /**
   * Whether the run observed the asset of the finding's location, so that not detecting it there
   * disproves it. A finding whose location is not an asset relies on the run as a whole.
   */
  public boolean proves(final Finding finding) {
    if (!succeeded) {
      return false;
    }
    FindingLocation location = finding.getLocation();
    Asset asset = location == null ? null : location.getAsset();
    if (asset == null) {
      return globalConclusive;
    }
    return observed(asset.getId());
  }

  /** The assets the run observed, from its scoped traces; empty when it scoped none. */
  public Set<String> observedAssetIds() {
    return succeeded ? conclusiveAssetIds : Set.of();
  }
}

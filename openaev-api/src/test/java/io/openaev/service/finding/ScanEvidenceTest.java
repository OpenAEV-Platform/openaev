package io.openaev.service.finding;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingLocation;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ScanEvidenceTest {

  private static Asset asset(String id) {
    Asset asset = new Asset();
    asset.setId(id);
    return asset;
  }

  private static ExecutionTrace scoped(ExecutionTraceStatus status, String assetId) {
    return new ExecutionTrace(
        null, status, List.of(assetId), "outcome", ExecutionTraceAction.EXECUTION, null, null);
  }

  private static ExecutionTrace agentTrace(
      ExecutionTraceStatus status, ExecutionTraceAction action, String assetId) {
    Agent agent = new Agent();
    agent.setId("agent-" + assetId);
    agent.setAsset(asset(assetId));
    return new ExecutionTrace(null, status, null, "agent", action, agent, Instant.now());
  }

  private static ExecutionTrace globalComplete(ExecutionTraceStatus status) {
    return new ExecutionTrace(
        null, status, null, "done", ExecutionTraceAction.COMPLETE, null, null);
  }

  /** A finding located on one asset. */
  private static Finding findingOn(String assetId) {
    FindingLocation location = new FindingLocation();
    location.setAsset(asset(assetId));
    location.setLocationKey("asset:" + assetId);
    Finding finding = new Finding();
    finding.setLocation(location);
    return finding;
  }

  /** A finding whose location is not an asset (a user, or unknown). */
  private static Finding findingWithoutAsset() {
    FindingLocation location = new FindingLocation();
    location.setLocationKey("unknown");
    Finding finding = new Finding();
    finding.setLocation(location);
    return finding;
  }

  @Test
  @DisplayName("a WARNING trace on an asset (no response) is not an observation, EXECUTED is")
  void warningIsNotObserved() {
    ScanEvidence evidence =
        ScanEvidence.of(
            ExecutionStatus.EXECUTED,
            List.of(
                scoped(ExecutionTraceStatus.EXECUTED, "a"),
                scoped(ExecutionTraceStatus.WARNING, "b")));

    assertThat(evidence.observed("a")).isTrue();
    assertThat(evidence.observed("b")).isFalse();
    assertThat(evidence.observed("c")).isFalse();
    assertThat(evidence.observedAssetIds()).containsExactly("a");
  }

  @Test
  @DisplayName("an error trace on an asset cancels an answer on it")
  void errorCancelsAnswer() {
    ScanEvidence evidence =
        ScanEvidence.of(
            ExecutionStatus.EXECUTED,
            List.of(
                scoped(ExecutionTraceStatus.EXECUTED, "a"),
                scoped(ExecutionTraceStatus.ERROR, "a")));

    assertThat(evidence.observed("a")).isFalse();
  }

  @Test
  @DisplayName("not counted traces (INFO) are ignored")
  void infoIgnored() {
    ScanEvidence evidence =
        ScanEvidence.of(
            ExecutionStatus.EXECUTED,
            List.of(
                scoped(ExecutionTraceStatus.INFO, "a"),
                scoped(ExecutionTraceStatus.EXECUTED, "b")));

    assertThat(evidence.observed("a")).isFalse();
    assertThat(evidence.proves(findingOn("b"))).isTrue();
  }

  @Test
  @DisplayName("an agent's COMPLETE trace scopes to the agent's asset, its steps do not")
  void agentCompleteTrace() {
    ScanEvidence evidence =
        ScanEvidence.of(
            ExecutionStatus.EXECUTED,
            List.of(
                agentTrace(ExecutionTraceStatus.EXECUTED, ExecutionTraceAction.EXECUTION, "x"),
                agentTrace(ExecutionTraceStatus.WARNING, ExecutionTraceAction.COMPLETE, "x"),
                agentTrace(ExecutionTraceStatus.EXECUTED, ExecutionTraceAction.COMPLETE, "y")));

    assertThat(evidence.observed("x")).isFalse();
    assertThat(evidence.observed("y")).isTrue();
  }

  @Test
  @DisplayName("a run that did not succeed proves nothing")
  void failedRunProvesNothing() {
    ScanEvidence evidence =
        ScanEvidence.of(ExecutionStatus.ERROR, List.of(scoped(ExecutionTraceStatus.EXECUTED, "a")));

    assertThat(evidence.observed("a")).isFalse();
    assertThat(evidence.proves(findingOn("a"))).isFalse();
    assertThat(evidence.observedAssetIds()).isEmpty();
  }

  @Test
  @DisplayName("without scoped traces, a plain global result proves every asset, a WARNING none")
  void globalFallback() {
    ExecutionTrace plain = globalComplete(ExecutionTraceStatus.EXECUTED);
    ExecutionTrace warning = globalComplete(ExecutionTraceStatus.WARNING);

    assertThat(ScanEvidence.of(ExecutionStatus.EXECUTED, List.of(plain)).proves(findingOn("a")))
        .isTrue();
    assertThat(
            ScanEvidence.of(ExecutionStatus.EXECUTED, List.of(plain))
                .proves(findingWithoutAsset()))
        .isTrue();
    assertThat(ScanEvidence.of(ExecutionStatus.EXECUTED, List.of(warning)).proves(findingOn("a")))
        .isFalse();
    assertThat(ScanEvidence.of(ExecutionStatus.EXECUTED, List.of()).proves(findingOn("a")))
        .isFalse();
  }
}

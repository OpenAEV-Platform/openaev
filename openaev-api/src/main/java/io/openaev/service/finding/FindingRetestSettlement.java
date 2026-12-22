package io.openaev.service.finding;

import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingLocation;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.repository.FindingRepository;
import io.openaev.finding.identity.FindingValueNormalizer;
import io.openaev.finding.identity.LocationIdentity.UnknownLocation;
import io.openaev.rest.inject.service.InjectService;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Settles findings on the evidence of a finished inject. Called by the inject finalization, in the
 * transaction that sets the final status, so the finding and the inject move together.
 *
 * <p><b>Re-tests.</b> A re-test that detected the finding again already set it {@link
 * FindingStatus#OPEN} with the re-test inject as its run, through the recording path ({@link
 * FindingRetestService#markDetected}). A re-test that did not detect it sets {@link
 * FindingStatus#NOT_REPRODUCED} with the re-test inject as its run only when it observed the
 * finding's asset ({@link ScanEvidence}): a target that gave no answer, a re-test that ended in
 * error, or an asset the re-test's launcher may not see proves nothing and the status is kept: the
 * detections on such an asset are recorded without it. Nor does a run disprove a finding it
 * recorded without an asset, by type and value: that detection may come from the finding's asset.
 * In every case the pending re-test is cleared and the re-test date stamped.
 *
 * <p><b>Recurring scans.</b> A regular run of a port scan (not a re-test) also settles the {@link
 * FindingStatus#OPEN} port findings of the same scan (same injector contract and content) on the
 * assets it observed and did not detect them on: such a finding is {@link
 * FindingStatus#NOT_REPRODUCED} with that run as the one that set it. A port finding it detected
 * again has been refreshed by the recording path (last seen, status inject). The findings on an
 * asset it did not observe, or that its launcher may not see, and the findings it recorded without
 * an asset, stay as they are.
 *
 * <p>Each status change is an update of the finding row, so the entity listener emits the finding
 * update event.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FindingRetestSettlement {

  /** The finding types a recurring scan settles: what a port scan observes open or closed. */
  static final Set<ContractOutputType> RESCAN_SETTLED_TYPES =
      Set.of(ContractOutputType.Port, ContractOutputType.PortsScan);

  private final FindingRepository findingRepository;
  // A provider: InjectService depends on this component through InjectStatusService
  private final ObjectProvider<InjectService> injectServiceProvider;

  /**
   * @param inject the inject that reached its final status
   * @param tenantId its tenant
   * @param finalStatus the status it reached
   * @param traces every trace of the inject, read for the per-asset evidence
   */
  public void settleFindingsOf(
      @NotNull final Inject inject,
      @NotNull final String tenantId,
      final ExecutionStatus finalStatus,
      @NotNull final List<ExecutionTrace> traces) {
    ScanEvidence evidence = ScanEvidence.of(finalStatus, traces);
    Instant now = Instant.now();
    boolean retest = settleRetests(inject, tenantId, evidence, now);
    if (!retest) {
      settleByRescan(inject, tenantId, evidence, now);
    }
  }

  /** Settles the findings the inject was re-testing; false when it re-tested none. */
  private boolean settleRetests(
      Inject inject, String tenantId, ScanEvidence evidence, Instant now) {
    List<Finding> pending =
        findingRepository.findAllByRetestInjectIdAndTenantId(inject.getId(), tenantId);
    if (pending.isEmpty()) {
      return false;
    }
    Set<ValueKey> recordedWithoutAsset = valuesRecordedWithoutAsset(inject, tenantId);
    Set<String> hiddenAssetIds =
        injectServiceProvider
            .getObject()
            .findAssetIdsHiddenFromLauncher(
                inject,
                pending.stream()
                    .map(FindingRetestSettlement::assetIdOf)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList());
    pending.forEach(
        finding ->
            settle(
                finding,
                inject.getId(),
                evidence.proves(finding)
                    && !onHiddenAsset(finding, hiddenAssetIds)
                    && !detectedWithoutAsset(finding, recordedWithoutAsset),
                now));
    findingRepository.saveAll(pending);
    return true;
  }

  @Nullable
  private static String assetIdOf(Finding finding) {
    FindingLocation location = finding.getLocation();
    return location == null || location.getAsset() == null ? null : location.getAsset().getId();
  }

  private static boolean onHiddenAsset(Finding finding, Set<String> hiddenAssetIds) {
    String assetId = assetIdOf(finding);
    return assetId != null && hiddenAssetIds.contains(assetId);
  }

  /** The status one finished re-test leaves on one finding. */
  static void settle(Finding finding, String retestInjectId, boolean conclusive, Instant now) {
    finding.setRetestInjectId(null);
    finding.setLastTested(now);
    boolean reproduced = retestInjectId.equals(finding.getStatusInjectId());
    if (reproduced) {
      return;
    }
    if (!conclusive) {
      log.info(
          "Re-test {} of finding {} is inconclusive: its asset was not observed,"
              + " status {} kept",
          retestInjectId,
          finding.getId(),
          finding.getStatus());
      return;
    }
    finding.setStatus(FindingStatus.NOT_REPRODUCED);
    finding.setStatusInjectId(retestInjectId);
  }

  /** Settles the open port findings of the same scan that this run observed and did not see. */
  private void settleByRescan(Inject inject, String tenantId, ScanEvidence evidence, Instant now) {
    if (inject.getInjectorContract().isEmpty()) {
      return;
    }
    Set<String> observed = observedAssetsTheLauncherMaySee(inject, evidence);
    if (observed.isEmpty()) {
      return;
    }
    List<Finding> candidates =
        findingRepository.findAllByStatusAndTypeInAndAssetIdInAndTenantId(
            FindingStatus.OPEN, RESCAN_SETTLED_TYPES, observed, tenantId);
    List<Finding> notSeen =
        candidates.stream().filter(finding -> notSeenByRescan(finding, inject, evidence)).toList();
    if (notSeen.isEmpty()) {
      return;
    }
    Set<ValueKey> recordedWithoutAsset = valuesRecordedWithoutAsset(inject, tenantId);
    List<Finding> settled =
        notSeen.stream()
            .filter(finding -> !detectedWithoutAsset(finding, recordedWithoutAsset))
            .toList();
    if (settled.isEmpty()) {
      return;
    }
    settled.forEach(
        finding -> {
          finding.setStatus(FindingStatus.NOT_REPRODUCED);
          finding.setStatusInjectId(inject.getId());
          finding.setLastTested(now);
        });
    findingRepository.saveAll(settled);
    log.info(
        "Run {} observed the assets of {} open port finding(s) of the same scan without detecting"
            + " them: not reproduced",
        inject.getId(),
        settled.size());
  }

  /**
   * The run's detections on an asset its launcher may not see are recorded without that asset, so
   * the run proves nothing there.
   */
  private Set<String> observedAssetsTheLauncherMaySee(Inject inject, ScanEvidence evidence) {
    Set<String> observed = evidence.observedAssetIds();
    Set<String> hiddenAssetIds =
        injectServiceProvider.getObject().findAssetIdsHiddenFromLauncher(inject, observed);
    return observed.stream()
        .filter(assetId -> !hiddenAssetIds.contains(assetId))
        .collect(Collectors.toSet());
  }

  /**
   * The findings the inject recorded without an asset, by type and value: a detection on an asset
   * its launcher may not see at that callback, or on an asset the tenant does not know. Read from
   * the recorded findings, so a change of clearance before the last callback leaves it as is.
   */
  private Set<ValueKey> valuesRecordedWithoutAsset(Inject inject, String tenantId) {
    return findingRepository
        .findUnlocatedValuesByInjectIdAndTenantId(inject.getId(), tenantId)
        .stream()
        .map(recorded -> ValueKey.of(recorded.getFindingType(), recorded.getFindingValue()))
        .collect(Collectors.toSet());
  }

  private static boolean detectedWithoutAsset(Finding finding, Set<ValueKey> recordedWithoutAsset) {
    // Nothing recorded without an asset: the finding's value is not normalized at all
    return !recordedWithoutAsset.isEmpty()
        && recordedWithoutAsset.contains(ValueKey.of(finding.getType(), finding.getValue()));
  }

  /**
   * A finding's type and value, normalized as on the unknown location: the host stays in the value
   * of an open port, so a detection on one host matches the finding of that host only.
   */
  private record ValueKey(ContractOutputType type, String value) {
    static ValueKey of(ContractOutputType type, String value) {
      return new ValueKey(
          type, FindingValueNormalizer.normalize(type, value, UnknownLocation.INSTANCE));
    }
  }

  /**
   * An open finding the given regular run disproves: produced by the same scan (same contract and
   * content, so the same ports in scope), not detected by this run, not under a pending re-test,
   * and its asset observed by this run.
   */
  static boolean notSeenByRescan(Finding finding, Inject run, ScanEvidence evidence) {
    if (finding.getStatus() != FindingStatus.OPEN
        || !RESCAN_SETTLED_TYPES.contains(finding.getType())
        || finding.getRetestInjectId() != null
        || run.getId().equals(finding.getStatusInjectId())) {
      return false;
    }
    Optional<Inject> source = FindingRetestService.sourceInject(finding);
    if (source.isEmpty() || run.getId().equals(source.get().getId())) {
      return false;
    }
    return sameScan(source.get(), run) && evidence.proves(finding);
  }

  /** Two runs of the same scan: same injector contract and same content (targets aside). */
  static boolean sameScan(Inject source, Inject run) {
    String sourceContract = source.getInjectorContract().map(InjectorContract::getId).orElse(null);
    String runContract = run.getInjectorContract().map(InjectorContract::getId).orElse(null);
    return sourceContract != null
        && sourceContract.equals(runContract)
        && Objects.equals(source.getContent(), run.getContent());
  }
}

package io.openaev.service.finding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.Asset;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingLocation;
import io.openaev.database.model.FindingOccurrence;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.repository.FindingRepository;
import io.openaev.rest.inject.service.InjectService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class FindingRetestSettlementTest {

  private static final String TENANT = "tenant-1";
  private static final String ORIGINAL_INJECT = "inject-original";
  private static final String RETEST_INJECT = "inject-retest";
  private static final String RESCAN_INJECT = "inject-rescan";
  private static final String CONTRACT = "contract-nmap-syn";
  private static final String ASSET_A = "asset-a";
  private static final String ASSET_B = "asset-b";

  private final FindingRepository findingRepository = mock(FindingRepository.class);

  @SuppressWarnings("unchecked")
  private final ObjectProvider<InjectService> injectServiceProvider = mock(ObjectProvider.class);

  private final FindingRetestSettlement settlement =
      new FindingRetestSettlement(findingRepository, injectServiceProvider);

  /** The launcher of every inject here may see every asset: the service hides none. */
  @BeforeEach
  void provideInjectService() {
    when(injectServiceProvider.getObject()).thenReturn(mock(InjectService.class));
  }

  // -- FIXTURES --

  private static Asset asset(String id) {
    Asset asset = new Asset();
    asset.setId(id);
    return asset;
  }

  private static ObjectNode content() {
    ObjectNode content = JsonNodeFactory.instance.objectNode();
    content.put("ports", "1-1000");
    return content;
  }

  private static Inject inject(String id) {
    InjectorContract contract = new InjectorContract();
    contract.setId(CONTRACT);
    Inject inject = new Inject();
    inject.setId(id);
    inject.setInjectorContract(contract);
    inject.setContent(content());
    return inject;
  }

  /** A port finding located on one asset (identity: Type + Value + Location). */
  private static Finding portFinding(String id, String assetId) {
    Finding finding = new Finding();
    finding.setId(id);
    finding.setType(ContractOutputType.Port);
    FindingLocation location = new FindingLocation();
    location.setId("location-" + assetId);
    location.setAsset(asset(assetId));
    location.setLocationKey("asset:" + assetId);
    finding.setLocation(location);
    FindingOccurrence occurrence = new FindingOccurrence();
    occurrence.setInject(inject(ORIGINAL_INJECT));
    occurrence.setDate(Instant.parse("2026-12-01T00:00:00Z"));
    finding.getOccurrences().add(occurrence);
    FindingRetestService.markDetected(finding, ORIGINAL_INJECT);
    return finding;
  }

  private static Finding pendingRetest(String assetId) {
    Finding finding = portFinding("finding-1", assetId);
    finding.setRetestInjectId(RETEST_INJECT);
    return finding;
  }

  /** A trace an injector scoped to one asset, as injector_common.outcomes sends it. */
  private static ExecutionTrace targetTrace(ExecutionTraceStatus status, String assetId) {
    return new ExecutionTrace(
        null,
        status,
        List.of(assetId),
        "target outcome",
        ExecutionTraceAction.EXECUTION,
        null,
        Instant.now());
  }

  private static ExecutionTrace globalComplete(ExecutionTraceStatus status) {
    return new ExecutionTrace(
        null, status, null, "1/1 targets scanned", ExecutionTraceAction.COMPLETE, null, null);
  }

  private void pending(String injectId, Finding... findings) {
    when(findingRepository.findAllByRetestInjectIdAndTenantId(injectId, TENANT))
        .thenReturn(List.of(findings));
  }

  // -- RE-TESTS --

  @Nested
  @DisplayName("Re-tests")
  class Retests {

    @Test
    @DisplayName("a re-test whose asset answered without the port sets not reproduced")
    void answeredRetestSetsNotReproduced() {
      Finding finding = pendingRetest(ASSET_A);
      pending(RETEST_INJECT, finding);

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A),
              globalComplete(ExecutionTraceStatus.EXECUTED)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.NOT_REPRODUCED);
      assertThat(finding.getStatusInjectId()).isEqualTo(RETEST_INJECT);
      assertThat(finding.getRetestInjectId()).isNull();
      assertThat(finding.getLastTested()).isNotNull();
      verify(findingRepository).saveAll(List.of(finding));
    }

    @Test
    @DisplayName(
        "a re-test whose asset gave no response (WARNING trace) keeps the status: inconclusive")
    void silentTargetKeepsStatus() {
      Finding finding = pendingRetest(ASSET_A);
      pending(RETEST_INJECT, finding);

      // WARNING is a success status: the inject still ends EXECUTED
      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.WARNING, ASSET_A),
              globalComplete(ExecutionTraceStatus.WARNING)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
      assertThat(finding.getStatusInjectId()).isEqualTo(ORIGINAL_INJECT);
      assertThat(finding.getRetestInjectId()).isNull();
      assertThat(finding.getLastTested()).isNotNull();
    }

    @Test
    @DisplayName("a group re-test settles the answering asset, the silent one keeps its status")
    void groupRetestSettlesPerAsset() {
      Finding onA = portFinding("finding-a", ASSET_A);
      onA.setRetestInjectId(RETEST_INJECT);
      Finding onB = portFinding("finding-b", ASSET_B);
      onB.setRetestInjectId(RETEST_INJECT);
      pending(RETEST_INJECT, onA, onB);

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A),
              targetTrace(ExecutionTraceStatus.WARNING, ASSET_B),
              globalComplete(ExecutionTraceStatus.WARNING)));

      assertThat(onA.getStatus()).isEqualTo(FindingStatus.NOT_REPRODUCED);
      assertThat(onB.getStatus()).isEqualTo(FindingStatus.OPEN);
      assertThat(onB.getRetestInjectId()).isNull();
    }

    @Test
    @DisplayName("a re-test without scoped traces relies on its global result being a plain run")
    void unscopedRetestUsesGlobalTraces() {
      Finding finding = pendingRetest(ASSET_A);
      pending(RETEST_INJECT, finding);

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(globalComplete(ExecutionTraceStatus.WARNING)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
    }

    @Test
    @DisplayName("a re-test that detected the finding again keeps it open")
    void reproducedRetestKeepsOpen() {
      Finding finding = pendingRetest(ASSET_A);
      FindingRetestService.markDetected(finding, RETEST_INJECT);
      pending(RETEST_INJECT, finding);

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
      assertThat(finding.getStatusInjectId()).isEqualTo(RETEST_INJECT);
      assertThat(finding.getRetestInjectId()).isNull();
      assertThat(finding.getLastTested()).isNotNull();
    }

    @Test
    @DisplayName("a re-test that ended in error proves nothing: the status is kept")
    void failedRetestKeepsStatus() {
      Finding finding = pendingRetest(ASSET_A);
      pending(RETEST_INJECT, finding);

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.ERROR,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
      assertThat(finding.getStatusInjectId()).isEqualTo(ORIGINAL_INJECT);
      assertThat(finding.getRetestInjectId()).isNull();
    }

    @Test
    @DisplayName("a re-test settles nothing by rescan")
    void retestDoesNotRescan() {
      pending(RETEST_INJECT, pendingRetest(ASSET_A));

      settlement.settleFindingsOf(
          inject(RETEST_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      verify(findingRepository, never())
          .findAllByStatusAndTypeInAndAssetIdInAndTenantId(
              any(), anyCollection(), anyCollection(), any());
    }

    @Test
    @DisplayName("a new detection after not reproduced opens the finding again")
    void detectionReopens() {
      Finding finding = pendingRetest(ASSET_A);
      FindingRetestSettlement.settle(finding, RETEST_INJECT, true, Instant.now());
      assertThat(finding.getStatus()).isEqualTo(FindingStatus.NOT_REPRODUCED);

      FindingRetestService.markDetected(finding, "inject-later");

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
      assertThat(finding.getStatusInjectId()).isEqualTo("inject-later");
    }

    @Test
    @DisplayName("a new finding starts open")
    void newFindingIsOpen() {
      assertThat(new Finding().getStatus()).isEqualTo(FindingStatus.OPEN);
    }
  }

  // -- RECURRING SCANS --

  @Nested
  @DisplayName("Recurring scans")
  class RecurringScans {

    private void candidates(Finding... findings) {
      when(findingRepository.findAllByStatusAndTypeInAndAssetIdInAndTenantId(
              eq(FindingStatus.OPEN), anyCollection(), anyCollection(), eq(TENANT)))
          .thenReturn(List.of(findings));
      when(findingRepository.findAllByRetestInjectIdAndTenantId(RESCAN_INJECT, TENANT))
          .thenReturn(List.of());
    }

    @Test
    @DisplayName("a conclusive run of the same scan without the port settles the open finding")
    void closedPortSettles() {
      Finding finding = portFinding("finding-1", ASSET_A);
      candidates(finding);

      settlement.settleFindingsOf(
          inject(RESCAN_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A),
              globalComplete(ExecutionTraceStatus.EXECUTED)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.NOT_REPRODUCED);
      assertThat(finding.getStatusInjectId()).isEqualTo(RESCAN_INJECT);
      assertThat(finding.getLastTested()).isNotNull();
      verify(findingRepository).saveAll(List.of(finding));
    }

    @Test
    @DisplayName("a run whose asset gave no response settles nothing")
    void silentAssetSettlesNothing() {
      candidates(portFinding("finding-1", ASSET_A));

      settlement.settleFindingsOf(
          inject(RESCAN_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.WARNING, ASSET_A),
              globalComplete(ExecutionTraceStatus.WARNING)));

      verify(findingRepository, never())
          .findAllByStatusAndTypeInAndAssetIdInAndTenantId(
              any(), anyCollection(), anyCollection(), any());
      verify(findingRepository, never()).saveAll(anyList());
    }

    @Test
    @DisplayName("a finding the run detected again stays open")
    void detectedAgainStaysOpen() {
      Finding finding = portFinding("finding-1", ASSET_A);
      FindingRetestService.markDetected(finding, RESCAN_INJECT);
      candidates(finding);

      settlement.settleFindingsOf(
          inject(RESCAN_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
      verify(findingRepository, never()).saveAll(anyList());
    }

    @Test
    @DisplayName("a finding of another scan (other contract or content) is not settled")
    void otherScanNotSettled() {
      Finding finding = portFinding("finding-1", ASSET_A);
      candidates(finding);
      Inject otherPorts = inject(RESCAN_INJECT);
      otherPorts.getContent().put("ports", "22");

      settlement.settleFindingsOf(
          otherPorts,
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
    }

    @Test
    @DisplayName("a finding on the silent asset of a partly observed run is not settled")
    void partlyObservedNotSettled() {
      Finding finding = portFinding("finding-1", ASSET_B);
      candidates(finding);

      settlement.settleFindingsOf(
          inject(RESCAN_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(
              targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A),
              targetTrace(ExecutionTraceStatus.WARNING, ASSET_B)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
    }

    @Test
    @DisplayName("a finding under a pending re-test is left to the re-test")
    void pendingRetestLeftAlone() {
      Finding finding = portFinding("finding-1", ASSET_A);
      finding.setRetestInjectId(RETEST_INJECT);
      candidates(finding);

      settlement.settleFindingsOf(
          inject(RESCAN_INJECT),
          TENANT,
          ExecutionStatus.EXECUTED,
          List.of(targetTrace(ExecutionTraceStatus.EXECUTED, ASSET_A)));

      assertThat(finding.getStatus()).isEqualTo(FindingStatus.OPEN);
    }
  }
}

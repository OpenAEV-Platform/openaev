package io.openaev.service.finding;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingObservation;
import io.openaev.database.model.FindingOccurrence;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.rest.finding.FindingService;
import io.openaev.rest.finding.form.ExternalFindingCloseInput;
import io.openaev.rest.finding.form.ExternalFindingIngestInput;
import io.openaev.rest.finding.form.ExternalFindingInput;
import io.openaev.rest.finding.form.ExternalFindingResult;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Deliberately NOT {@code @Transactional}: the ingest opens its own {@code REQUIRES_NEW}
 * transaction, so the fixtures are committed in their tenant through {@link
 * TenantScopedTransaction}. Deleting the tenant removes every row seeded or written here.
 */
@WithMockUser(isAdmin = true)
@DisplayName("External findings recorded through FindingService")
class ExternalFindingIngestServiceTest extends IntegrationTest {

  private static final String CVE = "CVE-2024-3094";
  private static final String TENABLE = "Tenable via XTM One";
  private static final String QUALYS = "Qualys via XTM One";
  private static final String XTM_ONE = "xtm_one";
  private static final String HOST = "web-01.corp.example";
  private static final String IP = "10.0.0.5";

  @Autowired private FindingService findingService;
  @Autowired private FindingRepository findingRepository;
  @Autowired private FindingOccurrenceRepository findingOccurrenceRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectComposer injectComposer;

  private String tenantId;
  private TxCtx ctx;

  @BeforeEach
  void setUp() throws Exception {
    endpointComposer.reset();
    injectComposer.reset();
    tenantId = tenantHelper.createTenant("external-findings").getId();
    ctx = TxCtx.forTenant(tenantId);
  }

  @AfterEach
  void cleanup() {
    tenantHelper.deleteCommittedTenants(tenantId);
  }

  @Nested
  @DisplayName("When a source reports a finding")
  class WhenASourceReportsAFinding {

    @Test
    @DisplayName("Should record a passive occurrence named by its source, on an asset created")
    void given_aNewFinding_should_recordAPassiveOccurrenceOnACreatedAsset() {
      // Arrange
      ExternalFindingInput reported = finding("t-1", CVE, HOST, IP);

      // Act
      ExternalFindingResult result = ingest(TENABLE, reported).getFirst();

      // Assert
      assertThat(result.outcome()).isEqualTo(ExternalFindingIngestService.CREATED);
      assertThat(result.status()).isEqualTo(FindingStatus.OPEN);
      assertThat(result.assetId()).isNotNull();
      Finding finding =
          inTenant(() -> findingRepository.findById(result.findingId()).orElseThrow());
      assertThat(finding.getObservation()).isEqualTo(FindingObservation.PASSIVE);
      assertThat(finding.getOrigin()).isEqualTo(XTM_ONE);
      FindingOccurrence occurrence = occurrence(result.occurrenceId());
      assertThat(occurrence.getObservation()).isEqualTo(FindingObservation.PASSIVE);
      assertThat(occurrence.getSource()).isEqualTo(TENABLE);
      assertThat(occurrence.getExternalId()).isEqualTo("t-1");
      assertThat(occurrence.getOrigin()).isEqualTo(XTM_ONE);
      assertThat(occurrence.getInject()).isNull();
      assertThat(occurrence.getAuthorId()).isNotNull();
    }

    @Test
    @DisplayName("Should change nothing when the source reports the same key again")
    void given_theSameKeyTwice_should_keepOneOccurrenceAndOneAsset() {
      // Arrange
      ExternalFindingResult first = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();

      // Act
      ExternalFindingResult second =
          ingest(TENABLE, finding("t-1", CVE, HOST.toUpperCase(), IP)).getFirst();

      // Assert
      assertThat(second.outcome()).isEqualTo(ExternalFindingIngestService.UNCHANGED);
      assertThat(second.findingId()).isEqualTo(first.findingId());
      assertThat(second.occurrenceId()).isEqualTo(first.occurrenceId());
      assertThat(second.assetId()).isEqualTo(first.assetId());
      assertThat(countOccurrences(first.findingId())).isEqualTo(1);
    }

    @Test
    @DisplayName("Should keep one finding with two occurrences when two sources report it")
    void given_twoSourcesOnOneAssetAndCve_should_keepOneFinding() {
      // Arrange
      ExternalFindingResult tenable = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();

      // Act
      ExternalFindingResult qualys =
          ingest(QUALYS, finding("q-9", CVE.toLowerCase(), HOST, IP)).getFirst();

      // Assert
      assertThat(qualys.findingId()).isEqualTo(tenable.findingId());
      assertThat(qualys.assetId()).isEqualTo(tenable.assetId());
      assertThat(countOccurrences(tenable.findingId())).isEqualTo(2);
    }

    @Test
    @DisplayName("Should reject a finding that names no asset key and record the rest of the batch")
    void given_aFindingWithoutAssetKey_should_rejectItAndRecordTheRest() {
      // Arrange
      ExternalFindingInput withoutKey =
          new ExternalFindingInput("t-3", CVE, null, null, null, null, null, null, null, null);
      ExternalFindingInput withKey = finding("t-4", CVE, "web-02", null);

      // Act
      List<ExternalFindingResult> results = ingest(TENABLE, withoutKey, withKey);

      // Assert
      assertThat(results)
          .extracting(ExternalFindingResult::outcome)
          .containsExactlyInAnyOrder(
              ExternalFindingIngestService.REJECTED, ExternalFindingIngestService.CREATED);
    }
  }

  @Nested
  @DisplayName("When the asset already exists")
  class WhenTheAssetAlreadyExists {

    @Test
    @DisplayName("Should reuse the asset named by id or matched by its keys")
    void given_anExistingEndpoint_should_reuseItByIdAndByKeys() {
      // Arrange
      String assetId = existingEndpoint("db-01", "10.0.0.9");

      // Act
      ExternalFindingResult byKeys =
          ingest(TENABLE, finding("t-2", CVE, "db-01", "10.0.0.9")).getFirst();
      ExternalFindingResult byId =
          ingest(
                  QUALYS,
                  new ExternalFindingInput(
                      "q-2", CVE, null, null, assetId, null, null, null, null, null))
              .getFirst();

      // Assert
      assertThat(byKeys.assetId()).isEqualTo(assetId);
      assertThat(byId.assetId()).isEqualTo(assetId);
      assertThat(byId.findingId()).isEqualTo(byKeys.findingId());
    }

    @Test
    @DisplayName("Should match one asset once for every finding of a batch that shares its keys")
    void given_aBatchOnOneHost_should_resolveOneAsset() {
      // Arrange
      ExternalFindingInput first = finding("t-5", CVE, HOST, IP);
      ExternalFindingInput second = finding("t-6", "CVE-2024-6387", HOST, IP);

      // Act
      List<ExternalFindingResult> results = ingest(TENABLE, first, second);

      // Assert
      assertThat(results).extracting(ExternalFindingResult::assetId).doesNotContainNull();
      assertThat(results.get(0).assetId()).isEqualTo(results.get(1).assetId());
      assertThat(results.get(0).findingId()).isNotEqualTo(results.get(1).findingId());
    }
  }

  @Nested
  @DisplayName("When a simulation detects the same finding")
  class WhenASimulationDetectsTheSameFinding {

    @Test
    @DisplayName("Should join the external finding and make it active")
    void given_aSimulationOnTheSameAssetAndCve_should_joinTheFindingAndMakeItActive() {
      // Arrange
      ExternalFindingResult external = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();
      Inject inject = inTenant(() -> simulationInject());
      DetectedFinding detection =
          DetectedFinding.builder()
              .type(ContractOutputType.CVE)
              .value(CVE)
              .field("cve")
              .name(CVE)
              .location(new AssetLocation(external.assetId()))
              .tagIds(Set.of())
              .build();

      // Act
      List<Finding> recorded =
          findingService.recordFindingsByInject(ctx, inject, List.of(detection));

      // Assert
      assertThat(recorded).extracting(Finding::getId).containsExactly(external.findingId());
      assertThat(countOccurrences(external.findingId())).isEqualTo(2);
      Finding finding =
          inTenant(() -> findingRepository.findById(external.findingId()).orElseThrow());
      assertThat(finding.getObservation()).isEqualTo(FindingObservation.ACTIVE);
    }
  }

  @Nested
  @DisplayName("When a source withdraws its findings")
  class WhenASourceWithdrawsItsFindings {

    @Test
    @DisplayName("Should resolve the finding once every occurrence is withdrawn")
    void given_everyOccurrenceWithdrawn_should_resolveTheFinding() {
      // Arrange
      ExternalFindingResult tenable = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();
      ingest(QUALYS, finding("q-1", CVE, HOST, IP));

      // Act
      ExternalFindingResult firstClose = close(TENABLE, "t-1").getFirst();
      FindingStatus afterFirst = statusOf(tenable.findingId());
      ExternalFindingResult secondClose = close(QUALYS, "q-1").getFirst();

      // Assert
      assertThat(firstClose.outcome()).isEqualTo(ExternalFindingIngestService.CLOSED);
      assertThat(afterFirst).isEqualTo(FindingStatus.OPEN);
      assertThat(secondClose.outcome()).isEqualTo(ExternalFindingIngestService.CLOSED);
      assertThat(statusOf(tenable.findingId())).isEqualTo(FindingStatus.RESOLVED);
      assertThat(occurrence(tenable.occurrenceId()).getClosedAt()).isNotNull();
    }

    @Test
    @DisplayName("Should reopen a resolved finding the source reports again")
    void given_aResolvedFindingReportedAgain_should_reopenIt() {
      // Arrange
      ExternalFindingResult tenable = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();
      close(TENABLE, "t-1");

      // Act
      ExternalFindingResult again = ingest(TENABLE, finding("t-1", CVE, HOST, IP)).getFirst();

      // Assert
      assertThat(again.outcome()).isEqualTo(ExternalFindingIngestService.REOPENED);
      assertThat(statusOf(tenable.findingId())).isEqualTo(FindingStatus.OPEN);
      assertThat(occurrence(tenable.occurrenceId()).getClosedAt()).isNull();
    }

    @Test
    @DisplayName("Should answer not found for a key the source never reported")
    void given_anUnknownKey_should_answerNotFound() {
      // Act
      ExternalFindingResult result = close(TENABLE, "unknown-key").getFirst();

      // Assert
      assertThat(result.outcome()).isEqualTo(ExternalFindingIngestService.NOT_FOUND);
    }
  }

  // -- HELPERS --

  private List<ExternalFindingResult> ingest(String source, ExternalFindingInput... findings) {
    return findingService.recordExternalFindings(
        ctx, tenantId, new ExternalFindingIngestInput(source, XTM_ONE, List.of(findings)));
  }

  private List<ExternalFindingResult> close(String source, String... externalIds) {
    return findingService.closeExternalFindings(
        ctx, tenantId, new ExternalFindingCloseInput(source, List.of(externalIds)));
  }

  private static ExternalFindingInput finding(
      String externalId, String cve, String hostname, String ip) {
    return new ExternalFindingInput(
        externalId,
        cve,
        null,
        Instant.parse("2026-12-01T09:00:00Z"),
        null,
        null,
        hostname,
        ip == null ? null : List.of(ip),
        null,
        null);
  }

  private String existingEndpoint(String hostname, String ip) {
    Endpoint endpoint =
        EndpointFixture.createEndpoint(
            hostname,
            Endpoint.PLATFORM_TYPE.Linux,
            Endpoint.PLATFORM_ARCH.x86_64,
            hostname,
            new String[] {ip});
    return inTenant(
        () ->
            endpointComposer
                .forEndpoint(endpoint)
                .withTenant(new Tenant(tenantId))
                .persist()
                .get()
                .getId());
  }

  private Inject simulationInject() {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  private FindingOccurrence occurrence(String occurrenceId) {
    return inTenant(() -> findingOccurrenceRepository.findById(occurrenceId).orElseThrow());
  }

  private FindingStatus statusOf(String findingId) {
    return inTenant(() -> findingRepository.findById(findingId).orElseThrow().getStatus());
  }

  private long countOccurrences(String findingId) {
    return inTenant(() -> findingOccurrenceRepository.countByFindingId(findingId));
  }

  private <T> T inTenant(Supplier<T> work) {
    return tenantTx.execute(ctx, work);
  }
}

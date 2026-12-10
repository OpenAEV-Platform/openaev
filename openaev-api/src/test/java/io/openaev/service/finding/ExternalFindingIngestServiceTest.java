package io.openaev.service.finding;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.rest.finding.form.ExternalFindingCloseInput;
import io.openaev.rest.finding.form.ExternalFindingIngestInput;
import io.openaev.rest.finding.form.ExternalFindingInput;
import io.openaev.rest.finding.form.ExternalFindingResult;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Not {@code @Transactional}: the ingest commits its own transaction, as a request does. The rows
 * of the test tenant are removed after each test.
 */
@WithMockUser(isAdmin = true)
@DisplayName("ExternalFindingIngestService (#10469)")
class ExternalFindingIngestServiceTest extends IntegrationTest {

  private static final String CVE = "CVE-2024-3094";
  private static final String TENABLE = "Tenable via XTM One";
  private static final String QUALYS = "Qualys via XTM One";
  private static final String XTM_ONE = "xtm_one";

  @Autowired private ExternalFindingIngestService ingestService;
  @Autowired private FindingRecordingService findingRecordingService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private DataSource dataSource;

  private JdbcTemplate jdbc;
  private String tenantId;
  private TxCtx ctx;

  @BeforeEach
  void seed() {
    jdbc = new JdbcTemplate(dataSource);
    tenantId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        tenantId,
        "external-findings-" + tenantId);
    ctx = TxCtx.forTenant(tenantId);
  }

  @AfterEach
  void sweep() {
    String ofTenant = " WHERE finding_id IN (SELECT finding_id FROM findings WHERE tenant_id = ?)";
    jdbc.update("DELETE FROM findings_tags" + ofTenant, tenantId);
    jdbc.update("DELETE FROM findings WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM assets WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM injects WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId);
  }

  @Test
  @DisplayName("records a PASSIVE occurrence named by its source, on an asset created once")
  void ingestCreatesPassiveFindingAndAsset() {
    List<ExternalFindingResult> results =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5"));

    ExternalFindingResult result = results.getFirst();
    assertThat(result.outcome()).isEqualTo(ExternalFindingIngestService.CREATED);
    assertThat(result.status()).isEqualTo(FindingStatus.OPEN);
    assertThat(count("SELECT count(*) FROM assets WHERE tenant_id = ?", tenantId)).isEqualTo(1);
    Map<String, Object> finding =
        jdbc.queryForMap(
            "SELECT finding_observation, finding_origin, finding_value FROM findings"
                + " WHERE finding_id = ?",
            result.findingId());
    assertThat(finding.get("finding_observation")).isEqualTo("PASSIVE");
    assertThat(finding.get("finding_origin")).isEqualTo(XTM_ONE);
    Map<String, Object> occurrence = occurrence(result.occurrenceId());
    assertThat(occurrence.get("finding_occurrence_observation")).isEqualTo("PASSIVE");
    assertThat(occurrence.get("finding_occurrence_source")).isEqualTo(TENABLE);
    assertThat(occurrence.get("finding_occurrence_external_id")).isEqualTo("t-1");
    assertThat(occurrence.get("finding_occurrence_origin")).isEqualTo(XTM_ONE);
    assertThat(occurrence.get("finding_occurrence_inject_id")).isNull();
    assertThat(occurrence.get("finding_occurrence_author_id")).isNotNull();
  }

  @Test
  @DisplayName("is idempotent on the source and its key")
  void ingestTwiceIsIdempotent() {
    ExternalFindingResult first =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5")).getFirst();
    ExternalFindingResult second =
        ingest(TENABLE, finding("t-1", CVE, "WEB-01.corp.example", "10.0.0.5")).getFirst();

    assertThat(second.outcome()).isEqualTo(ExternalFindingIngestService.UNCHANGED);
    assertThat(second.findingId()).isEqualTo(first.findingId());
    assertThat(second.occurrenceId()).isEqualTo(first.occurrenceId());
    assertThat(countOccurrences(first.findingId())).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM assets WHERE tenant_id = ?", tenantId)).isEqualTo(1);
  }

  @Test
  @DisplayName("two sources on one asset and CVE make one finding with two occurrences")
  void twoSourcesOneFinding() {
    ExternalFindingResult tenable =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5")).getFirst();
    ExternalFindingResult qualys =
        ingest(QUALYS, finding("q-9", "cve-2024-3094", "web-01.corp.example", "10.0.0.5"))
            .getFirst();

    assertThat(qualys.findingId()).isEqualTo(tenable.findingId());
    assertThat(countOccurrences(tenable.findingId())).isEqualTo(2);
    assertThat(count("SELECT count(*) FROM findings WHERE tenant_id = ?", tenantId)).isEqualTo(1);
  }

  @Test
  @DisplayName("a simulation detecting the same CVE on the asset joins the finding, made ACTIVE")
  void simulationJoinsExternalFinding() {
    ExternalFindingResult external =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5")).getFirst();
    Inject inject = seedInject();

    tenantTx.execute(
        ctx,
        () ->
            findingRecordingService.recordFindingsByInject(
                ctx,
                inject,
                List.of(
                    DetectedFinding.builder()
                        .type(ContractOutputType.CVE)
                        .value(CVE)
                        .field("cve")
                        .name(CVE)
                        .location(new AssetLocation(external.assetId()))
                        .tagIds(Set.of())
                        .build())));

    assertThat(count("SELECT count(*) FROM findings WHERE tenant_id = ?", tenantId)).isEqualTo(1);
    assertThat(countOccurrences(external.findingId())).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT finding_observation FROM findings WHERE finding_id = ?",
                String.class,
                external.findingId()))
        .isEqualTo("ACTIVE");
  }

  @Test
  @DisplayName("an asset named by id or matched by its keys is reused, never duplicated")
  void matchesExistingAsset() {
    String assetId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at, asset_updated_at,"
            + " tenant_id, asset_hostname, asset_ips, endpoint_platform, endpoint_arch)"
            + " VALUES (?, 'db-01', 'Endpoint', now(), now(), ?, 'db-01', ARRAY['10.0.0.9'],"
            + " 'Linux', 'x86_64')",
        assetId,
        tenantId);

    ExternalFindingResult byKeys =
        ingest(TENABLE, finding("t-2", CVE, "db-01", "10.0.0.9")).getFirst();
    ExternalFindingResult byId =
        ingest(
                QUALYS,
                new ExternalFindingInput(
                    "q-2", CVE, null, null, assetId, null, null, null, null, null))
            .getFirst();

    assertThat(byKeys.assetId()).isEqualTo(assetId);
    assertThat(byId.assetId()).isEqualTo(assetId);
    assertThat(byId.findingId()).isEqualTo(byKeys.findingId());
    assertThat(count("SELECT count(*) FROM assets WHERE tenant_id = ?", tenantId)).isEqualTo(1);
  }

  @Test
  @DisplayName("a finding with no asset key is rejected, the rest of the batch recorded")
  void rejectsFindingWithoutAssetKey() {
    List<ExternalFindingResult> results =
        ingest(
            TENABLE,
            new ExternalFindingInput("t-3", CVE, null, null, null, null, null, null, null, null),
            finding("t-4", CVE, "web-02", null));

    assertThat(results)
        .extracting(ExternalFindingResult::outcome)
        .containsExactlyInAnyOrder(
            ExternalFindingIngestService.REJECTED, ExternalFindingIngestService.CREATED);
  }

  @Test
  @DisplayName("withdrawing every occurrence resolves the finding; a new report reopens it")
  void closeResolvesThenReportReopens() {
    ExternalFindingResult tenable =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5")).getFirst();
    ingest(QUALYS, finding("q-1", CVE, "web-01.corp.example", "10.0.0.5"));

    ExternalFindingResult closedOne = close(TENABLE, "t-1", "unknown-key").getFirst();
    assertThat(closedOne.outcome()).isEqualTo(ExternalFindingIngestService.CLOSED);
    assertThat(statusOf(tenable.findingId())).isEqualTo("OPEN");

    List<ExternalFindingResult> closedTwo = close(QUALYS, "q-1");
    assertThat(closedTwo.getFirst().outcome()).isEqualTo(ExternalFindingIngestService.CLOSED);
    assertThat(statusOf(tenable.findingId())).isEqualTo("RESOLVED");
    assertThat(occurrence(tenable.occurrenceId()).get("finding_occurrence_closed_at")).isNotNull();

    ExternalFindingResult again =
        ingest(TENABLE, finding("t-1", CVE, "web-01.corp.example", "10.0.0.5")).getFirst();
    assertThat(again.outcome()).isEqualTo(ExternalFindingIngestService.REOPENED);
    assertThat(statusOf(tenable.findingId())).isEqualTo("OPEN");
    assertThat(occurrence(tenable.occurrenceId()).get("finding_occurrence_closed_at")).isNull();
  }

  @Test
  @DisplayName("an unknown key answers not_found")
  void closeUnknownKey() {
    assertThat(close(TENABLE, "nope").getFirst().outcome())
        .isEqualTo(ExternalFindingIngestService.NOT_FOUND);
  }

  // -- HELPERS --

  private List<ExternalFindingResult> ingest(String source, ExternalFindingInput... findings) {
    return tenantTx.execute(
        ctx,
        () ->
            ingestService.ingest(
                tenantId, new ExternalFindingIngestInput(source, XTM_ONE, List.of(findings))));
  }

  private List<ExternalFindingResult> close(String source, String... externalIds) {
    return tenantTx.execute(
        ctx,
        () ->
            ingestService.close(
                tenantId, new ExternalFindingCloseInput(source, List.of(externalIds))));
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

  private Inject seedInject() {
    String injectId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, inject_title, inject_created_at, inject_updated_at,"
            + " inject_depends_duration, inject_all_teams, inject_enabled, tenant_id)"
            + " VALUES (?, 'external findings inject', now(), now(), 0, false, true, ?)",
        injectId,
        tenantId);
    Inject inject = new Inject();
    inject.setId(injectId);
    InjectStatus status = new InjectStatus();
    status.setTrackingSentDate(Instant.parse("2026-12-02T09:00:00Z"));
    inject.setStatus(status);
    return inject;
  }

  private Map<String, Object> occurrence(String occurrenceId) {
    return jdbc.queryForMap(
        "SELECT * FROM finding_occurrences WHERE finding_occurrence_id = ?", occurrenceId);
  }

  private String statusOf(String findingId) {
    return jdbc.queryForObject(
        "SELECT finding_status FROM findings WHERE finding_id = ?", String.class, findingId);
  }

  private long countOccurrences(String findingId) {
    return count(
        "SELECT count(*) FROM finding_occurrences WHERE finding_occurrence_finding_id = ?",
        findingId);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }
}

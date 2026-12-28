package io.openaev.api.stix_process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.securityContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Vulnerability;
import io.openaev.database.model.VulnerabilityAffectedProduct;
import io.openaev.database.repository.VulnerabilityRepository;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.VulnerabilityFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Not {@code @Transactional}: a transaction around the test would hide both what the endpoint does
 * with its connections and what it leaves behind when it fails.
 */
@WithMockUser(isAdmin = true)
@DisplayName("STIX bundle processing with its real transaction boundaries")
class StixApiTransactionBoundaryTest extends IntegrationTest {

  private static final String PROCESS_BUNDLE_URI = "/api/tenants/{tenantId}/stix/process-bundle";
  private static final Path VULNERABILITIES_BUNDLE =
      Path.of("src/test/resources/stix-bundles/security-coverage-only-vulns.json");

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private VulnerabilityRepository vulnerabilityRepository;

  @Value("${spring.datasource.hikari.maximum-pool-size}")
  private int poolSize;

  @MockitoBean private OpenCTIConnectorService openCTIConnectorService;

  private ConnectorBase connector;
  private String tenantId;
  // What the creation of a tenant may bring.
  private int initialScenarios;

  @BeforeEach
  void setUp() throws Exception {
    tenantId = tenantHelper.createTenantWithCurrentUser("stix-tx-boundary").getId();
    initialScenarios = countOfTenant("scenarios");
    connector = mock(ConnectorBase.class);
    when(connector.getUrl()).thenReturn("https://opencti.local");
    when(connector.isRegistered()).thenReturn(true);
    when(openCTIConnectorService.getConnectorBase(anyString())).thenReturn(Optional.of(connector));
  }

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM injects WHERE inject_scenario IN"
            + " (SELECT scenario_id FROM scenarios WHERE tenant_id = ?)",
        tenantId);
    jdbc.update("DELETE FROM security_coverages WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM scenarios WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM payloads WHERE tenant_id = ?", tenantId);
    tenantHelper.deleteCommittedTenants(tenantId);
  }

  @Test
  @DisplayName(
      "given more bundles of one coverage than the pool has connections, should leave connections"
          + " to the other requests while they wait")
  void given_moreBundlesThanConnections_should_leaveConnectionsToOtherRequests() throws Exception {
    // Arrange: the first bundle keeps the lock of the coverage while OpenCTI is slow to answer
    CountDownLatch pushing = new CountDownLatch(1);
    CountDownLatch openCtiAnswers = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              pushing.countDown();
              openCtiAnswers.await(1, TimeUnit.MINUTES);
              return null;
            })
        .when(openCTIConnectorService)
        .pushSecurityCoverageStixBundle(any(), eq(tenantId));
    String event = event("security-coverage--" + UUID.randomUUID(), "2026-01-01T00:00:00Z");
    SecurityContext caller = SecurityContextHolder.getContext();
    Callable<Integer> request = () -> process(event, caller);
    int waiting = poolSize + 2;

    try (ExecutorService executor = Executors.newFixedThreadPool(waiting + 1)) {
      List<Future<Integer>> statuses = new ArrayList<>();
      try {
        // Act
        statuses.add(executor.submit(request));
        assertThat(pushing.await(30, TimeUnit.SECONDS)).isTrue();
        for (int i = 0; i < waiting; i++) {
          statuses.add(executor.submit(request));
        }

        // Assert: every bundle got past its first database reads, and one more read is served
        verify(openCTIConnectorService, timeout(20_000).times(waiting + 1))
            .acknowledgeReceivedOfCoverage(anyString(), anyString(), eq(tenantId));
        assertThat(countOfTenant("scenarios")).isEqualTo(initialScenarios + 1);
      } finally {
        openCtiAnswers.countDown();
      }
      for (Future<Integer> status : statuses) {
        assertThat(status.get(1, TimeUnit.MINUTES)).isEqualTo(200);
      }
    }
    assertThat(countOfTenant("security_coverages")).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "given vulnerabilities with affected products and no contract, should generate their"
          + " installed-version checks, again at each update of the coverage")
  void given_vulnerabilitiesWithAffectedProducts_should_generateInstalledVersionChecks()
      throws Exception {
    // Arrange: the first check of a platform creates its contract while the others are not built
    List<String> cves = List.of("CVE-2099-10001", "CVE-2099-10002", "CVE-2099-10003");
    tenantTx.execute(
        TxCtx.forTenant(tenantId),
        () -> {
          injectorFixture.getWellKnownOaevImplantInjector(tenantId);
          cves.forEach(this::saveVulnerabilityAffectingChrome);
        });
    String coverageId = "security-coverage--" + UUID.randomUUID();
    SecurityContext caller = SecurityContextHolder.getContext();

    for (String modified : List.of("2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z")) {
      // Act
      int status = process(event(coverageId, modified, cves.toArray(String[]::new)), caller);

      // Assert: one enabled check per vulnerability on each of the three platforms
      assertThat(status).isEqualTo(200);
      assertThat(
              jdbc.queryForObject(
                  "SELECT count(*) FROM injects JOIN security_coverages"
                      + " ON security_coverage_scenario = inject_scenario"
                      + " WHERE security_coverages.tenant_id = ? AND inject_enabled",
                  Integer.class,
                  tenantId))
          .isEqualTo(cves.size() * 3);
    }
  }

  @Test
  @DisplayName(
      "given a failure once the scenario is built, should leave nothing behind, so that the bundle"
          + " can be processed later")
  void given_failureOnceTheScenarioIsBuilt_should_leaveNothingBehind() throws Exception {
    // Arrange: read once everything is written, to build the link sent to OpenCTI
    when(connector.isRegistered()).thenThrow(new IllegalStateException("boom")).thenReturn(true);
    String event = event("security-coverage--" + UUID.randomUUID(), "2026-01-01T00:00:00Z");
    SecurityContext caller = SecurityContextHolder.getContext();

    // Act
    process(event, caller);

    // Assert
    verify(openCTIConnectorService)
        .acknowledgeProcessedOfCoverage(anyString(), anyString(), eq(true), eq(tenantId));
    assertThat(countOfTenant("security_coverages")).isZero();
    assertThat(countOfTenant("scenarios")).isEqualTo(initialScenarios);
    process(event, caller);
    assertThat(countOfTenant("scenarios")).isEqualTo(initialScenarios + 1);
  }

  @Test
  @DisplayName(
      "given OpenCTI refusing the link, should keep the scenario and report the error on the work")
  void given_openCtiRefusingTheLink_should_keepTheScenarioAndReportTheError() throws Exception {
    // Arrange
    doThrow(new ConnectorError("refused"))
        .when(openCTIConnectorService)
        .pushSecurityCoverageStixBundle(any(), eq(tenantId));

    // Act
    int status =
        process(
            event("security-coverage--" + UUID.randomUUID(), "2026-01-01T00:00:00Z"),
            SecurityContextHolder.getContext());

    // Assert
    assertThat(status).isEqualTo(200);
    assertThat(countOfTenant("scenarios")).isEqualTo(initialScenarios + 1);
    verify(openCTIConnectorService)
        .acknowledgeProcessedOfCoverage(anyString(), anyString(), eq(true), eq(tenantId));
  }

  private int process(String event, SecurityContext caller) throws Exception {
    return mvc.perform(
            post(PROCESS_BUNDLE_URI, tenantId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(event)
                .with(securityContext(caller))
                .with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int countOfTenant(String table) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE tenant_id = ?", Integer.class, tenantId);
  }

  private void saveVulnerabilityAffectingChrome(String externalId) {
    Vulnerability vulnerability = VulnerabilityFixture.createVulnerabilityInput(externalId);
    vulnerability.setTenant(new Tenant(tenantId));
    vulnerability.setAffectedProducts(
        new ArrayList<>(
            List.of(
                VulnerabilityAffectedProduct.builder()
                    .vendor("google")
                    .product("chrome")
                    .versionEndExcluding("120.0.6099.109")
                    .build())));
    vulnerabilityRepository.save(vulnerability);
  }

  /** The event OpenCTI posts for a coverage of the given vulnerabilities. */
  private String event(String coverageId, String modified, String... cves) throws Exception {
    ObjectNode root = (ObjectNode) mapper.readTree(Files.readString(VULNERABILITIES_BUNDLE));
    ObjectNode bundle = (ObjectNode) root.path("event").path("stix_objects");
    ObjectNode coverage = (ObjectNode) bundle.path("objects").get(0);
    ObjectNode vulnerability = (ObjectNode) bundle.path("objects").get(1);
    coverage.put("id", coverageId).put("modified", modified);
    ArrayNode objects = bundle.putArray("objects").add(coverage);
    for (String cve : cves) {
      objects.add(
          vulnerability
              .deepCopy()
              .put("id", "vulnerability--" + UUID.randomUUID())
              .put("name", cve));
    }
    ((ObjectNode) root.path("event")).put("stix_objects", mapper.writeValueAsString(bundle));
    return mapper.writeValueAsString(root);
  }
}

package io.openaev.api.attackpath;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.attackpath.AttackPathExecution;
import io.openaev.database.model.attackpath.AttackPathExecutionFinding;
import io.openaev.database.model.attackpath.AttackPathFinding;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository;
import io.openaev.database.repository.attackpath.AttackPathFindingRepository;
import io.openaev.service.attackpath.AttackPathGraphService;
import io.openaev.service.attackpath.dto.AttackPathDTO;
import io.openaev.service.attackpath.dto.AttackPathNodeDTO;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/**
 * Collapsed graph mode (issue 6647, ADR-003): the DB-aggregated view returned for large
 * simulations, and the automatic full/collapsed switch. Seeds a tiny graph and drives the service
 * directly; the threshold is set low so a small simulation exercises the switch.
 */
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = {"openaev.attackpath.collapse-threshold=2"})
@DisplayName("attack path collapsed mode and automatic switching")
class AttackPathCollapsedTest extends IntegrationTest {

  private static final String SIM = "SIM-COLLAPSED";

  @Autowired private AttackPathGraphService graphService;
  @Autowired private AttackPathExecutionRepository executionRepository;
  @Autowired private AttackPathFindingRepository findingRepository;
  @Autowired private EndpointComposer endpointComposer;

  @BeforeEach
  void seedSmallGraph() {
    Tenant tenant = new Tenant(Tenant.DEFAULT_TENANT_UUID);
    // dc-01: one prevented, one detected-but-not-prevented -> ORANGE (worst-case); dc-02: two
    // prevented -> GREEN. nmap sprays both, hydra only hits dc-01.
    String nmapDc01 = execution(tenant, "nmap", "dc-01", "Prevented", "Not Detected");
    execution(tenant, "hydra", "dc-01", "Not Prevented", "Detected");
    String nmapDc02 = execution(tenant, "nmap", "dc-02", "Prevented", "Not Detected");
    execution(tenant, "nmap", "dc-02", "Prevented", "Not Detected");
    // dc-01: one credential + one CVE; dc-02: the same credential value (shared). Each finding is
    // linked to a producing execution on its endpoint (the graph invariant).
    finding(tenant, "dc-01", "credentials", "admin:secret", nmapDc01);
    finding(tenant, "dc-01", "cve", "CVE-2026-1", nmapDc01);
    finding(tenant, "dc-02", "credentials", "admin:secret", nmapDc02);
    entityManager.flush();
  }

  @Test
  @DisplayName("collapsed returns aggregated endpoint groups, grouped edges and counters")
  void collapsedShape() {
    AttackPathDTO dto = graphService.buildCollapsedGraph(SIM);

    assertThat(dto.mode()).isEqualTo("collapsed");
    assertThat(dto.attackPathExecutions()).as("no per-execution feed in collapsed").isEmpty();
    assertThat(dto.staticAttackPathFindings()).as("no per-finding nodes in collapsed").isEmpty();

    List<AttackPathNodeDTO> endpoints = nodesOfType(dto, "ASSET");
    List<AttackPathNodeDTO> injectors = nodesOfType(dto, "INJECTOR");
    assertThat(endpoints).as("one node per endpoint").hasSize(2);
    assertThat(injectors).as("nmap and hydra").hasSize(2);

    AttackPathNodeDTO dc01 = endpointByLabel(endpoints, "dc-01");
    AttackPathNodeDTO dc02 = endpointByLabel(endpoints, "dc-02");
    assertThat(dc01.getStatus()).as("mixed prevention -> ORANGE").isEqualTo("ORANGE");
    assertThat(dc02.getStatus()).as("all prevented -> GREEN").isEqualTo("GREEN");
    assertThat(dc01.getFindingCounts()).containsEntry("credentials", 1L).containsEntry("cve", 1L);
    assertThat(dc02.getFindingCounts()).containsEntry("credentials", 1L);

    // nmap->dc-01, hydra->dc-01, nmap->dc-02 (count 2): three grouped edges.
    assertThat(dto.attackPathEdges()).hasSize(3);
    assertThat(dto.attackPathEdges().stream().mapToInt(e -> e.getCount()).sum())
        .as("edges group all four executions")
        .isEqualTo(4);

    assertThat(dto.counters().endpoints()).isEqualTo(2);
    assertThat(dto.counters().credentials()).as("distinct credential value, shared").isEqualTo(1);
    assertThat(dto.counters().cves()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "given endpoints with findings, should score each by its findings times its criticality"
          + " weight")
  void given_findingsOnEndpoints_should_scoreEachByItsCriticalityWeight() {
    // Arrange
    endpointComposer.reset();
    Endpoint critical = EndpointFixture.createEndpoint();
    critical.setCriticality(AssetCriticality.HIGH);
    String criticalId = endpointComposer.forEndpoint(critical).persist().get().getId();
    Tenant tenant = new Tenant(Tenant.DEFAULT_TENANT_UUID);
    String run = execution(tenant, "nmap", criticalId, "Prevented", "Not Detected");
    finding(tenant, criticalId, "cve", "CVE-2026-2", run);
    entityManager.flush();

    // Act
    List<AttackPathNodeDTO> endpoints = nodesOfType(graphService.buildCollapsedGraph(SIM), "ASSET");

    // Assert
    AttackPathNodeDTO dc01 = endpointByLabel(endpoints, "dc-01");
    assertThat(dc01.getChokepointWeight())
        .as("an endpoint with no criticality weighs as LOW")
        .isEqualTo(AssetCriticality.LOW.getChokepointWeight());
    assertThat(dc01.getChokepointScore()).as("two findings x 1").isEqualTo(2L);
    AttackPathNodeDTO high =
        endpoints.stream().filter(n -> criticalId.equals(n.getRef())).findFirst().orElseThrow();
    assertThat(high.getChokepointWeight()).isEqualTo(AssetCriticality.HIGH.getChokepointWeight());
    assertThat(high.getChokepointScore())
        .isEqualTo((long) AssetCriticality.HIGH.getChokepointWeight());
  }

  @Test
  @DisplayName("above the threshold the graph auto-switches to collapsed")
  void autoSwitchAboveThreshold() {
    assertThat(graphService.buildGraph(SIM, null).mode()).isEqualTo("collapsed");
  }

  @Test
  @DisplayName("the mode parameter forces full or collapsed")
  void modeOverride() {
    assertThat(graphService.buildGraph(SIM, "full").mode()).isEqualTo("full");
    assertThat(graphService.buildGraph(SIM, "collapsed").mode()).isEqualTo("collapsed");
  }

  private String execution(
      Tenant tenant, String injector, String endpoint, String prevention, String detection) {
    AttackPathExecution e = new AttackPathExecution();
    e.setTenant(tenant);
    e.setSimulationId(SIM);
    e.setSourceKind("INJECTOR");
    e.setSourceInjector(injector);
    e.setTargetKind("ASSET");
    e.setTargetAssetId(endpoint);
    e.setTargetKey(endpoint);
    e.setTargetHostname(endpoint);
    e.setExecutedAt(Instant.parse("2026-06-18T08:00:00Z"));
    e.setPreventionStatus(prevention);
    e.setDetectionStatus(detection);
    return executionRepository.save(e).getId();
  }

  private void finding(
      Tenant tenant, String endpoint, String type, String value, String executionId) {
    AttackPathFinding f = new AttackPathFinding();
    f.setTenant(tenant);
    f.setSimulationId(SIM);
    f.setType(type);
    f.setValue(value);
    f.setEndpointId(endpoint);
    f.setEndpointKey(endpoint);
    String findingId = findingRepository.save(f).getId();

    AttackPathExecutionFinding link = new AttackPathExecutionFinding();
    link.setExecutionId(executionId);
    link.setFindingId(findingId);
    entityManager.persist(link);
  }

  private static List<AttackPathNodeDTO> nodesOfType(AttackPathDTO dto, String type) {
    return dto.attackPathNodes().stream().filter(n -> type.equals(n.getType())).toList();
  }

  private static AttackPathNodeDTO endpointByLabel(List<AttackPathNodeDTO> nodes, String label) {
    return nodes.stream()
        .filter(n -> label.equals(n.getLabel()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("endpoint node not found: " + label));
  }
}

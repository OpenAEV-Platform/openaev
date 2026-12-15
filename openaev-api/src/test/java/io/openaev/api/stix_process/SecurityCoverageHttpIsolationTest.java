package io.openaev.api.stix_process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.service.stix.StixService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * HTTP isolation proof for {@code security_coverages} through the real STIX endpoint.
 *
 * <p>Deliberately NOT {@code @Transactional}: each HTTP call must run in its own transaction with
 * its own tenant scope.
 */
@WithMockUser(isAdmin = true)
@DisplayName("security_coverages isolation through STIX HTTP endpoint")
class SecurityCoverageHttpIsolationTest extends IntegrationTest {
  private static final Path STIX_BUNDLE_PATH =
      Path.of("src/test/resources/stix-bundles/security-coverage-without-objects.json");

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private StixService stixService;
  @Autowired private TestUserHolder testUserHolder;

  @MockitoBean private OpenCTIConnectorService openCTIConnectorService;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("sec-cov-http-iso-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("sec-cov-http-iso-b").getId();

    ConnectorBase connector = mock(ConnectorBase.class);
    when(connector.getUrl()).thenReturn("https://opencti.local");
    when(connector.isRegistered()).thenReturn(true);
    when(openCTIConnectorService.getConnectorBase(anyString()))
        .thenAnswer(invocation -> java.util.Optional.of(connector));
  }

  @AfterEach
  void cleanup() {
    if (tenantA != null || tenantB != null) {
      jdbc.update(
          "DELETE FROM security_coverage_send_job WHERE security_coverage_send_job_simulation IN "
              + "(SELECT exercise_id FROM exercises WHERE tenant_id IN (?, ?))",
          tenantA,
          tenantB);
      jdbc.update(
          "DELETE FROM scenario_mails_reply_to WHERE scenario_id IN "
              + "(SELECT scenario_id FROM scenarios WHERE tenant_id IN (?, ?))",
          tenantA,
          tenantB);
      jdbc.update("DELETE FROM exercises WHERE tenant_id IN (?, ?)", tenantA, tenantB);
      jdbc.update("DELETE FROM security_coverages WHERE tenant_id IN (?, ?)", tenantA, tenantB);
      tenantHelper.deleteCommittedTenants(tenantA, tenantB);
    }
  }

  @Test
  @DisplayName("same security-coverage external id can exist once per tenant through tenant path")
  void sameExternalIdCanExistPerTenant() throws Exception {
    String externalId = "security-coverage--" + UUID.randomUUID();
    JsonNode payloadA = loadBundlePayload(externalId, "tenant-a");
    JsonNode payloadB = loadBundlePayload(externalId, "tenant-b");

    stixService.processBundle(TxCtx.forTenant(tenantA), payloadA.asText(), testUserHolder.get());
    stixService.processBundle(TxCtx.forTenant(tenantB), payloadB.asText(), testUserHolder.get());

    Integer countA =
        jdbc.queryForObject(
            "SELECT count(*) FROM security_coverages"
                + " WHERE security_coverage_external_id = ? AND tenant_id = ?",
            Integer.class,
            externalId,
            tenantA);
    Integer countB =
        jdbc.queryForObject(
            "SELECT count(*) FROM security_coverages"
                + " WHERE security_coverage_external_id = ? AND tenant_id = ?",
            Integer.class,
            externalId,
            tenantB);
    Integer total =
        jdbc.queryForObject(
            "SELECT count(*) FROM security_coverages WHERE security_coverage_external_id = ?",
            Integer.class,
            externalId);

    assertEquals(1, countA, "tenant A should own exactly one row for this external id");
    assertEquals(1, countB, "tenant B should own exactly one row for this external id");
    assertEquals(2, total, "same external id must be isolated per tenant");
  }

  private JsonNode loadBundlePayload(String externalId, String contentSuffix) throws Exception {
    JsonNode root = mapper.readTree(Files.readString(STIX_BUNDLE_PATH));
    JsonNode stixObjectsNode = root.path("event").path("stix_objects");
    ObjectNode stixBundle =
        (ObjectNode)
            (stixObjectsNode.isTextual()
                ? mapper.readTree(stixObjectsNode.asText())
                : stixObjectsNode.deepCopy());

    ObjectNode coverage = (ObjectNode) stixBundle.withArray("objects").get(0);
    coverage.put("id", externalId);
    coverage.put("name", "Security Coverage " + contentSuffix);
    coverage.put("description", "security coverage " + contentSuffix);

    ((ObjectNode) root.path("event")).put("stix_objects", mapper.writeValueAsString(stixBundle));
    return root.get("event").get("stix_objects");
  }
}

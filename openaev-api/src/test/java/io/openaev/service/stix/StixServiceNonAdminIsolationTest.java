package io.openaev.service.stix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectRepository;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.annotation.Resource;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Non-admin counterpart of {@link StixServiceTenantIsolationTest}: the injector-contract scoping
 * fix must not depend on RBAC being bypassed by {@code isAdmin = true}. Runs as a non-admin holding
 * only {@code MANAGE_STIX_BUNDLE} in the tenant.
 */
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("StixApi scopes the payload-supporting injector lookup for a non-admin caller")
class StixServiceNonAdminIsolationTest extends IntegrationTest {

  private static final Set<Capability> MANAGE_STIX_BUNDLE = Set.of(Capability.MANAGE_STIX_BUNDLE);

  @Resource protected ObjectMapper mapper;

  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private InjectRepository injectRepository;
  @Autowired private StixService stixService;
  @Autowired private TestUserHolder testUserHolder;

  // Same reasoning as StixApiTenantIsolationTest: the real bean only exposes connectors
  // configured at context startup, so stub one for the freshly-seeded tenant.
  @MockitoBean private OpenCTIConnectorService openCTIConnectorService;

  private String tenantA;
  private JsonNode stixSecurityCoverageWithDomainName;

  @BeforeEach
  void seedTenantWithPayloadSupportingInjector() throws Exception {
    tenantA =
        tenantHelper
            .createTenantWithCapabilities("stix-nonadmin-iso-a", MANAGE_STIX_BUNDLE)
            .getId();
    stixSecurityCoverageWithDomainName =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-with-domain-name.json");

    ConnectorBase connectorBase = mock(ConnectorBase.class);
    when(connectorBase.getUrl()).thenReturn("http://localhost/opencti");
    when(openCTIConnectorService.getConnectorBase(eq(tenantA)))
        .thenReturn(Optional.of(connectorBase));
  }

  @Test
  @DisplayName(
      "a non-admin processing a bundle with DNS indicators under tenant A's path links the DNS"
          + " resolution payload's contract to A's injector")
  void nonAdminProcessingBundleUnderTenantPathLinksDnsResolutionContractToTenantInjector()
      throws Exception {
    Scenario createdScenario =
        stixService.processBundle(
            TxCtx.forTenant(tenantA),
            stixSecurityCoverageWithDomainName.asText(),
            testUserHolder.get());
    Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());

    assertThat(injects)
        .as("DNS resolution indicators in the bundle must become injects, not be silently dropped")
        .anyMatch(
            inject ->
                inject.getPayload().isPresent()
                    && inject.getPayload().get() instanceof DnsResolution);
  }

  private JsonNode loadJsonWithStixObjects(String filePath) throws IOException {
    String rawJson = IOUtils.toString(new FileInputStream(filePath), StandardCharsets.UTF_8);
    JsonNode rootNode = mapper.readTree(rawJson);

    JsonNode eventNode = rootNode.get("event");
    if (eventNode != null && eventNode.has("stix_objects")) {
      JsonNode stixObjectsNode = eventNode.get("stix_objects");

      if (!stixObjectsNode.isTextual()) {
        ((ObjectNode) eventNode).put("stix_objects", mapper.writeValueAsString(stixObjectsNode));
      }
    }

    return rootNode.get("event").get("stix_objects");
  }
}

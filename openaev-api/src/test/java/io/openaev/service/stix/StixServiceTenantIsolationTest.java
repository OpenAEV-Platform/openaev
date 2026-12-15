package io.openaev.service.stix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.api.stix_process.StixApi;
import io.openaev.context.TxCtx;
import io.openaev.database.model.DnsResolution;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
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
 * With {@code injectors} activated, processing a STIX security-coverage bundle under a tenant path
 * must still resolve the tenant's payload-supporting injectors and link generated payloads (DNS
 * resolution, drop-file, ...) to them. Regression test for a gap found alongside the sibling {@code
 * ThreatArsenalApi}/{@code PayloadApi} bugs: {@link StixApi#processBundle} had no {@code TxCtx}, so
 * {@code PayloadService#getDynamicDnsResolutionPayload} (via {@code
 * createDynamicDnsResolutionPayload} -&gt; {@code synchroniseInjectorContractBasedOnPayload})'s
 * read of the v2-scoped {@code injectors} table saw zero rows and bailed out before creating the
 * injector contract - the DNS resolution indicators in the bundle were silently dropped instead of
 * becoming injects.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("StixApi scopes the payload-supporting injector lookup to the caller's tenant")
class StixServiceTenantIsolationTest extends IntegrationTest {

  @Resource protected ObjectMapper mapper;

  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private InjectRepository injectRepository;
  @Autowired private StixService stixService;
  @Autowired private TestUserHolder testUserHolder;

  // The real bean only exposes connectors configured at context startup (one per
  // openaev.xtm.opencti.{tenantId} property, bound in @PostConstruct), so a freshly-seeded
  // tenant with a random id can never have a real one. Stub just enough (an active connector so
  // buildSecurityCoverageFromStix does not fail before reaching the injector lookup this test
  // targets); the ack calls are void and no-op on an unstubbed mock.
  @MockitoBean private OpenCTIConnectorService openCTIConnectorService;

  private String tenantA;
  private JsonNode stixSecurityCoverageWithDomainName;

  @BeforeEach
  void seedTenantWithPayloadSupportingInjector() throws Exception {
    // Tenant onboarding already registers the built-in (payload-supporting) injector for the new
    // tenant - see TenantIsolationTestHelper's javadoc.
    tenantA = tenantHelper.createTenantWithCurrentUser("stix-iso-a").getId();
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
      "processing a bundle with DNS indicators under tenant A's path links the DNS resolution"
          + " payload's contract to A's injector")
  void processingBundleUnderTenantPathLinksDnsResolutionContractToTenantInjector()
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

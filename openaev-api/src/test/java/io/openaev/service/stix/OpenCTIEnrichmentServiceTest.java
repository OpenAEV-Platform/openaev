package io.openaev.service.stix;

import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAsset;
import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAssetGroup;
import static io.openaev.opencti.service.OpenCTIEnrichmentService.DRAFT_SKIPPED_MESSAGE;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.service.OpenCTIEnrichmentService;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.configuration.Configuration;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.socket.PortFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(withCapabilities = {Capability.MANAGE_STIX_BUNDLE})
@DisplayName("STIX API Integration Tests")
class OpenCTIEnrichmentServiceTest extends IntegrationTest {
  public static final String T_1003 = "T1003";

  @Resource protected ObjectMapper mapper;
  @Autowired private EntityManager entityManager;

  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private SecurityCoverageRepository securityCoverageRepository;

  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private TagRuleComposer tagRuleComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private UserComposer userComposer;
  @Autowired protected TestUserHolder testUserHolder;

  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @MockitoSpyBean private SecurityCoverageService securityCoverageService;
  @MockitoSpyBean private OpenCTIConnectorService openCTIConnectorService;
  @Autowired private OpenCTIEnrichmentService openCTIEnrichmentService;

  private final String stixSecurityCoverageFilePath =
      "src/test/resources/stix-bundles/security-coverage.json";

  private static ClientAndServer mockServer;

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    mockServer = new ClientAndServer(Configuration.configuration(), PortFactory.findFreePort());
    String tenantKey = "openaev.xtm.opencti." + Tenant.DEFAULT_TENANT_UUID;
    registry.add(
        tenantKey + ".url", () -> String.format("http://localhost:%d/", mockServer.getLocalPort()));
    registry.add(tenantKey + ".enable", () -> "true");
    registry.add(tenantKey + ".token", () -> "test-token");
    registry.add(
        "openaev.test.connector.url",
        () -> String.format("http://localhost:%d/", mockServer.getLocalPort()));
  }

  @AfterAll
  void after() {
    if (mockServer != null) {
      mockServer.stop();
    }
  }

  @BeforeEach
  void setUp() throws Exception {

    attackPatternComposer.reset();
    vulnerabilityComposer.reset();
    tagRuleComposer.reset();
    endpointComposer.reset();
    assetGroupComposer.reset();
    payloadComposer.reset();
    injectorContractComposer.reset();
    tagComposer.reset();
    userComposer.reset();

    attackPatternComposer
        .forAttackPattern(AttackPatternFixture.createAttackPatternsWithExternalId(T_1003))
        .persist();

    Asset hostname =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpointOnlyWithHostname())
            .persist()
            .get();
    Asset seenIp =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpointOnlyWithSeenIP())
            .persist()
            .get();
    Asset localIp =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpointOnlyWithLocalIP())
            .persist()
            .get();

    assetGroupComposer
        .forAssetGroup(AssetGroupFixture.createAssetGroupWithAssets("no assets", new ArrayList<>()))
        .persist();

    assetGroupComposer
        .forAssetGroup(
            AssetGroupFixture.createAssetGroupWithAssets(
                "Complete", new ArrayList<>(Arrays.asList(hostname, seenIp, localIp))))
        .persist();

    injectorContractComposer
        .forInjectorContract(
            InjectorContractFixture.createInjectorContract(createContentWithFieldAsset()))
        .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
        .withVulnerability(
            vulnerabilityComposer.forVulnerability(
                VulnerabilityFixture.createVulnerabilityInput("CVE-2025-56785")))
        .persist();

    injectorContractComposer
        .forInjectorContract(
            InjectorContractFixture.createInjectorContract(createContentWithFieldAssetGroup()))
        .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
        .withVulnerability(
            vulnerabilityComposer.forVulnerability(
                VulnerabilityFixture.createVulnerabilityInput("CVE-2025-56786")))
        .persist();

    injectorContractComposer
        .forInjectorContract(injectorContractFixture.getWellKnownSingleManualContract())
        .persist();

    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("Import STIX Bundles")
  class ImportStixBundles {

    @Test
    @DisplayName(
        "Should build nothing and acknowledge the work when the coverage is in an OpenCTI draft")
    void shouldBuildNothingWhenSecurityCoverageIsInOpenCtiDraft() throws Exception {
      // PREPARE
      CTIEvent draftEvent = loadJsonWithStixObjects(stixSecurityCoverageFilePath);
      draftEvent.getInternal().setDraftId("8f1c1b52-0a3c-4c6f-9a55-2d0f3f1f7a10");
      draftEvent.getInternal().setTrigger("create");
      long scenariosBefore = scenarioRepository.count();
      long coveragesBefore = securityCoverageRepository.count();
      long injectsBefore = injectRepository.count();

      // EXECUTE
      OpenCTIEnrichmentService.BundleImportReport report =
          openCTIEnrichmentService.processBundle(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              draftEvent,
              Tenant.DEFAULT_TENANT_UUID,
              testUserHolder.get());

      // VERIFY
      assertThat(report.scenarioId()).isNull();
      assertThat(report.importSummary()).isEqualTo(DRAFT_SKIPPED_MESSAGE);
      entityManager.flush();
      entityManager.clear();
      assertThat(scenarioRepository.count()).isEqualTo(scenariosBefore);
      assertThat(securityCoverageRepository.count()).isEqualTo(coveragesBefore);
      assertThat(injectRepository.count()).isEqualTo(injectsBefore);
    }

    @Test
    @DisplayName("Should build the scenario when the draft id is blank (live graph)")
    void shouldBuildScenarioWhenDraftIdIsBlank() throws Exception {
      // PREPARE
      CTIEvent liveEvent = loadJsonWithStixObjects(stixSecurityCoverageFilePath);
      liveEvent.getInternal().setDraftId("");
      liveEvent.getInternal().setTrigger("create");

      // EXECUTE
      OpenCTIEnrichmentService.BundleImportReport report =
          openCTIEnrichmentService.processBundle(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              liveEvent,
              Tenant.DEFAULT_TENANT_UUID,
              testUserHolder.get());

      // VERIFY
      assertThat(scenarioRepository.findById(report.scenarioId())).isPresent();
      assertThat(injectRepository.findByScenarioId(report.scenarioId())).isNotEmpty();
    }
  }

  @Nested
  @DisplayName("Failed STIX bundles")
  class FailedStixBundles {

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = {
          // rejected by the processing rules: no security coverage
          "{\"type\": \"bundle\", \"id\": \"bundle--1234\", \"objects\": []}",
          // unexpected error: not a valid STIX bundle
          "{\"type\": \"bundle\", \"id\": \"bundle--1234\"}"
        })
    @DisplayName("Should acknowledge the work in error and build nothing")
    void given_failingBundle_should_acknowledgeWorkInError(String stixObjects) throws Exception {
      // Arrange
      CTIEvent event = loadJsonWithStixObjects(stixSecurityCoverageFilePath);
      event.getEvent().setStixObjects(stixObjects);
      String workId = event.getInternal().getWorkId();
      long scenariosBefore = scenarioRepository.count();

      // Act
      OpenCTIEnrichmentService.BundleImportReport report =
          openCTIEnrichmentService.processBundle(
              TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
              event,
              Tenant.DEFAULT_TENANT_UUID,
              testUserHolder.get());

      // Assert
      assertThat(report).isNull();
      verify(openCTIConnectorService)
          .acknowledgeProcessedOfCoverage(
              eq(workId), anyString(), eq(true), eq(Tenant.DEFAULT_TENANT_UUID));
      assertThat(scenarioRepository.count()).isEqualTo(scenariosBefore);
    }
  }

  private CTIEvent loadJsonWithStixObjects(String filePath) throws IOException {
    String rawJson = IOUtils.toString(new FileInputStream(filePath), StandardCharsets.UTF_8);
    JsonNode rootNode = mapper.readTree(rawJson);

    JsonNode eventNode = rootNode.get("event");
    if (eventNode != null && eventNode.has("stix_objects")) {
      JsonNode stixObjectsNode = eventNode.get("stix_objects");

      if (!stixObjectsNode.isTextual()) {
        ((ObjectNode) eventNode).put("stix_objects", mapper.writeValueAsString(stixObjectsNode));
      }
    }

    return mapper.treeToValue(rootNode, CTIEvent.class);
  }
}

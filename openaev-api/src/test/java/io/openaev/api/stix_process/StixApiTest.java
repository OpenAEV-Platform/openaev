package io.openaev.api.stix_process;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.database.model.Scenario.AWAITING_APPROVAL;
import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAsset;
import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAssetGroup;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.utils.constants.StixConstants.STIX_PLATFORMS_AFFINITY;
import static io.openaev.utils.constants.StixConstants.STIX_TYPE_AFFINITY;
import static io.openaev.utils.fixtures.VulnerabilityFixture.CVE_2023_48788;
import static java.util.Collections.emptyList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.database.model.Tag;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.SecurityCoverageRepository;
import io.openaev.database.repository.SettingRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.AssetGroupService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.stix.SecurityCoverageService;
import io.openaev.stix.objects.constants.CommonProperties;
import io.openaev.telemetry.metric_collectors.ResultsMetricCollector;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.constants.StixConstants;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.configuration.Configuration;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.socket.PortFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(withCapabilities = {Capability.MANAGE_STIX_BUNDLE})
@DisplayName("STIX API Integration Tests")
class StixApiTest extends IntegrationTest {

  public static final String T_1531 = "T1531";
  public static final String T_1003 = "T1003";

  @Resource protected ObjectMapper mapper;
  @Autowired private MockMvc mvc;
  @Autowired private EntityManager entityManager;

  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private SecurityCoverageRepository securityCoverageRepository;
  @Autowired private AssetGroupService assetGroupService;

  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private TagRuleComposer tagRuleComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private ConnectorInstanceComposer connectorInstanceComposer;
  @Autowired private ConnectorInstanceConfigurationComposer connectorInstanceConfigurationComposer;
  @Autowired private CatalogConnectorComposer catalogConnectorComposer;
  @Autowired private UserComposer userComposer;

  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @MockitoSpyBean private SecurityCoverageService securityCoverageService;
  @MockitoSpyBean private LicenseCacheManager licenseCacheManager;
  @MockitoSpyBean private PreviewFeatureService previewFeatureService;
  @MockitoSpyBean private ResultsMetricCollector resultsMetricCollector;
  @Autowired private CacheManager cacheManager;
  @Autowired private SettingRepository settingRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;

  private JsonNode stixSecurityCoverage;
  private JsonNode stixSecurityCoverageTwoCoverages;
  private JsonNode stixSecurityCoverageNoDuration;
  private JsonNode stixSecurityCoverageNoPlatformAffinity;
  private JsonNode stixSecurityCoverageWithoutTtps;
  private JsonNode stixSecurityCoverageWithoutVulns;
  private JsonNode stixSecurityCoverageWithoutObjects;
  private JsonNode stixSecurityCoverageOnlyVulns;
  private JsonNode stixSecurityCoverageWithDomainName;
  private JsonNode stixSecurityCoverageWithArtifact;
  private JsonNode stixSecurityCoverageWithFailingArtifact;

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
        "openaev.enabled-dev-features",
        () -> PreviewFeature.MARKING + "," + PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS);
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

    stixSecurityCoverage =
        loadJsonWithStixObjects("src/test/resources/stix-bundles/security-coverage.json");

    stixSecurityCoverageTwoCoverages =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-two-coverage-objects.json");

    stixSecurityCoverageNoDuration =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-no-duration.json");

    stixSecurityCoverageNoPlatformAffinity =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-no-platform-affinity.json");

    stixSecurityCoverageWithoutTtps =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-without-ttps.json");

    stixSecurityCoverageWithoutVulns =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-without-vulns.json");

    stixSecurityCoverageWithoutObjects =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-without-objects.json");

    stixSecurityCoverageOnlyVulns =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-only-vulns.json");

    stixSecurityCoverageWithDomainName =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-with-domain-name.json");

    stixSecurityCoverageWithArtifact =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-with-artifact.json");

    stixSecurityCoverageWithFailingArtifact =
        loadJsonWithStixObjects(
            "src/test/resources/stix-bundles/security-coverage-with-failing-artifact.json");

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
  }

  @Nested
  @DisplayName("Import STIX Bundles")
  class ImportStixBundles {

    @Test
    @DisplayName(
        "When Security Coverage SDO has no platforms affinity property, should force adding default platforms tag to scenario")
    void
        whenSecurityCoverageSDOHasNoPlatformsAffinityProperty_shouldForceAddingDefaultPlatformsTagToScenario()
            throws Exception {
      String response =
          mvc.perform(
                  processBundleRequest(
                      mapper.writeValueAsString(stixSecurityCoverageNoPlatformAffinity)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      verify(securityCoverageService).pushSecurityCoverageBundleWithExternalURI(any());
      assertThat(response).isNotBlank();
      String scenarioId = JsonPath.read(response, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();

      Tag customTagLinux = tagRepository.findByName(Tag.SECURITY_COVERAGE_LINUX_TAG_NAME).get();
      Tag customTagWindows = tagRepository.findByName(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME).get();
      Tag customTagMacOS = tagRepository.findByName(Tag.SECURITY_COVERAGE_MACOS_TAG_NAME).get();

      assertThat(createdScenario.getTags())
          .containsExactlyInAnyOrder(customTagLinux, customTagWindows, customTagMacOS);
    }

    @Test
    @DisplayName("Eligible asset groups are assigned by tag rule")
    void eligibleAssetGroupsAreAssignedByTagRule() throws Exception {
      Set<Domain> domains =
          domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
      String label = "custom-label";
      tagRuleComposer
          .forTagRule(TagRuleFixture.createDefaultTagRule())
          .withTag(
              tagComposer.forTag(TagFixture.getTagWithText(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME)))
          .withAssetGroup(
              assetGroupComposer
                  .forAssetGroup(
                      AssetGroupFixture.createDefaultAssetGroup("%s asset group".formatted(label)))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint())))
          .persist();

      AttackPatternComposer.Composer attackPatternWrapper =
          attackPatternComposer.forAttackPattern(
              AttackPatternFixture.createAttackPatternsWithExternalId(T_1531));
      injectorContractComposer
          .forInjectorContract(
              InjectorContractFixture.createInjectorContractWithPlatforms(
                  List.of(Endpoint.PLATFORM_TYPE.Windows).toArray(Endpoint.PLATFORM_TYPE[]::new)))
          .withAttackPattern(attackPatternWrapper)
          .withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand()))
          .persist();

      entityManager.flush();
      entityManager.clear();

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverage, CommonProperties.LABELS.toString(), null, List.of(label), 0);

      String response =
          mvc.perform(processBundleRequest(mapper.writeValueAsString(updated)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      entityManager.flush();
      entityManager.clear();

      assertThat(response).isNotBlank();
      String scenarioId = JsonPath.read(response, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      Tag customTagLinux = tagRepository.findByName(Tag.SECURITY_COVERAGE_LINUX_TAG_NAME).get();
      Tag customTagWindows = tagRepository.findByName(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME).get();
      Tag customTagMacOS = tagRepository.findByName(Tag.SECURITY_COVERAGE_MACOS_TAG_NAME).get();

      assertThat(createdScenario.getTags())
          .containsExactlyInAnyOrder(customTagLinux, customTagWindows, customTagMacOS);

      List<Inject> injects =
          createdScenario.getInjects().stream()
              .filter(i -> i.getInjectorContract().get().getPayload() != null)
              .toList();
      assertThat(injects).hasSize(1);

      Inject inject = injects.getFirst();
      Set<AssetGroup> desiredAssetGroups =
          assetGroupService.fetchAssetGroupsFromScenarioTagRules(createdScenario);
      assertThat(inject.getAssetGroups())
          .containsExactlyInAnyOrderElementsOf(desiredAssetGroups.stream().toList());
    }

    @Test
    @DisplayName("Should return 200 OK when STIX bundle has no security coverage")
    void shouldReturn200OKWhenNoSecurityCoverage() throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.TYPE.toString(),
              "x-other-type",
              emptyList(),
              0);

      mvc.perform(processBundleRequest(mapper.writeValueAsString(updated)))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return 200 OK when STIX bundle has multiple security coverages")
    void shouldReturn200OKWhenMultipleSecurityCoverages() throws Exception {
      // Simulate bundle with two identical security coverages
      String content = mapper.writeValueAsString(stixSecurityCoverageTwoCoverages);

      mvc.perform(processBundleRequest(content)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return 400 when STIX JSON is malformed")
    void shouldReturnBadRequestWhenStixJsonIsInvalid() throws Exception {
      String invalidJson =
          """
            {
              "not-a-valid-json":
            }
          """;

      mvc.perform(processBundleRequest(invalidJson)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Should return 400 when STIX bundle has invalid structure")
    void shouldReturnBadRequestWhenStixStructureInvalid() throws Exception {
      String structurallyInvalidStix =
          """
            {
              "type": "bundle",
              "id": "bundle--1234"
            }
          """;

      mvc.perform(processBundleRequest(structurallyInvalidStix)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName(
        "Should create the scenario from stix bundle and not set recurrence end if not specified")
    void shouldCreateScenarioNoEnd() throws Exception {
      String response =
          mvc.perform(
                  processBundleRequest(mapper.writeValueAsString(stixSecurityCoverageNoDuration)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat(response).isNotBlank();
      String scenarioId = JsonPath.read(response, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();

      // -- ASSERT Scenario --
      assertThat(createdScenario.getRecurrence()).isEqualTo("P1D");
      assertThat(createdScenario.getRecurrenceEnd()).isNull();
      assertThat(createdScenario.getTags().stream().map(Tag::getName).toList())
          .containsExactlyInAnyOrder(
              Tag.SECURITY_COVERAGE_LINUX_TAG_NAME,
              Tag.SECURITY_COVERAGE_MACOS_TAG_NAME,
              Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME);
    }

    @Test
    @DisplayName("Should record the caller as scheduler of the scenario it schedules")
    void given_scheduledCoverage_should_recordCallerAsScheduler() throws Exception {
      // Arrange
      String callerId = currentUser().getId();

      // Act
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));

      // Assert
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getScheduledBy()).extracting(User::getId).isEqualTo(callerId);
    }

    @Test
    @DisplayName("Should keep the scheduler of a scenario already scheduled")
    void given_alreadyScheduledScenario_should_keepItsScheduler() throws Exception {
      // Arrange
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      User scheduler = userComposer.forUser(UserFixture.getUser()).persist().get();
      Scenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      scenario.setScheduledBy(scheduler);
      scenarioRepository.save(scenario);
      entityManager.flush();
      entityManager.clear();
      JsonNode newerCoverage =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Act
      getScenarioIdResponse(mapper.writeValueAsString(newerCoverage));

      // Assert
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getScheduledBy())
          .extracting(User::getId)
          .isEqualTo(scheduler.getId());
    }

    @Test
    @DisplayName("Should record the caller as scheduler of a scheduled scenario that has none")
    void given_scheduledScenarioWithoutScheduler_should_recordCallerAsScheduler() throws Exception {
      // Arrange
      String callerId = currentUser().getId();
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      scenario.setScheduledBy(null);
      scenarioRepository.save(scenario);
      entityManager.flush();
      entityManager.clear();
      JsonNode newerCoverage =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Act
      getScenarioIdResponse(mapper.writeValueAsString(newerCoverage));

      // Assert
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getRecurrence()).isNotNull();
      assertThat(updatedScenario.getScheduledBy()).extracting(User::getId).isEqualTo(callerId);
    }

    @Test
    @DisplayName("Should return 200 OK even when security coverage is already saved")
    void shouldReturn200OKEvenWhenSecurityCoverageIsAlreadySaved() throws Exception {
      mvc.perform(processBundleRequest(mapper.writeValueAsString(stixSecurityCoverage)))
          .andExpect(status().isOk());

      entityManager.flush();
      entityManager.clear();

      mvc.perform(processBundleRequest(mapper.writeValueAsString(stixSecurityCoverage)))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return 200 OK even when security coverage is Obsolete")
    void shouldReturn200OKEvenWhenSecurityCoverageIsObsolete() throws Exception {
      Instant reference = Instant.parse("2025-12-31T10:43:56Z");
      JsonNode referenceInput =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              reference.toString(),
              emptyList(),
              0);

      mvc.perform(processBundleRequest(mapper.writeValueAsString(referenceInput)))
          .andExpect(status().isOk());

      entityManager.flush();
      entityManager.clear();

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              reference.minus(30, ChronoUnit.DAYS).toString(),
              emptyList(),
              0);

      // Push an old Stix
      mvc.perform(processBundleRequest(mapper.writeValueAsString(updated)))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should count a scenario as created only when a bundle creates one")
    void given_successiveBundlesOfOneCoverage_should_countOnlyCreatedScenarios() throws Exception {
      // Arrange
      Instant reference = Instant.parse("2026-01-31T10:00:00Z");
      String first = bundleModifiedAt(reference);
      String obsolete = bundleModifiedAt(reference.minus(1, ChronoUnit.DAYS));
      String newer = bundleModifiedAt(reference.plus(1, ChronoUnit.DAYS));
      String newest = bundleModifiedAt(reference.plus(2, ChronoUnit.DAYS));

      // Act & Assert: the first bundle creates the scenario
      String scenarioId = getScenarioIdResponse(first);
      verify(resultsMetricCollector, times(1)).recordCoverageScenarioCreated();
      entityManager.flush();
      entityManager.clear();

      // Act & Assert: rejected bundles create nothing
      mvc.perform(processBundleRequest(first)).andExpect(status().isOk());
      mvc.perform(processBundleRequest(obsolete)).andExpect(status().isOk());
      verify(resultsMetricCollector, times(1)).recordCoverageScenarioCreated();
      verify(resultsMetricCollector, times(1)).recordCoverageScenarioGenerated();

      // Act & Assert: a newer bundle updates the same scenario
      assertThat(getScenarioIdResponse(newer)).isEqualTo(scenarioId);
      verify(resultsMetricCollector, times(1)).recordCoverageScenarioCreated();
      verify(resultsMetricCollector, times(2)).recordCoverageScenarioGenerated();
      entityManager.flush();
      entityManager.clear();

      // Act & Assert: a deleted scenario is created again
      scenarioRepository.deleteById(scenarioId);
      entityManager.flush();
      entityManager.clear();
      assertThat(getScenarioIdResponse(newest)).isNotEqualTo(scenarioId);
      verify(resultsMetricCollector, times(2)).recordCoverageScenarioCreated();
    }

    private String bundleModifiedAt(Instant modified) throws JsonProcessingException {
      return mapper.writeValueAsString(
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              modified.toString(),
              emptyList(),
              0));
    }

    @Test
    @DisplayName("Should create the scenario from stix bundle")
    void shouldCreateScenario() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();

      // -- ASSERT Scenario --
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");
      assertThat(createdScenario.getDescription())
          .isEqualTo("Security coverage test plan for threat context XYZ.");
      assertThat(createdScenario.getSecurityCoverage().getExternalId())
          .isEqualTo("security-coverage--4c3b91e2-3b47-4f84-b2e6-d27e3f0581c1");
      assertThat(createdScenario.getRecurrence()).asString().isEqualTo("P1D");
      // recurrence duration is set to P30D
      assertThat(createdScenario.getRecurrenceStart().getNano()).isEqualTo(0);
      assertThat(createdScenario.getRecurrenceEnd())
          .isEqualTo(createdScenario.getRecurrenceStart().plus(30, ChronoUnit.DAYS));
      assertThat(createdScenario.getTags().stream().map(Tag::getName).toList())
          .containsExactlyInAnyOrder(
              Tag.SECURITY_COVERAGE_LINUX_TAG_NAME,
              Tag.SECURITY_COVERAGE_MACOS_TAG_NAME,
              Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME);

      // -- ASSERT Security Coverage --
      assertThat(createdScenario.getSecurityCoverage().getAttackPatternRefs()).hasSize(3);

      StixRefToExternalRef stixRef1 =
          new StixRefToExternalRef(
              "attack-pattern--a24d97e6-401c-51fc-be24-8f797a35d1f1", List.of(T_1531));
      StixRefToExternalRef stixRef2 =
          new StixRefToExternalRef(
              "attack-pattern--033921be-85df-5f05-8bc0-d3d9fc945db9", List.of(T_1003));
      StixRefToExternalRef stixRef3 =
          new StixRefToExternalRef(
              "attack-pattern--c1fad538-bb66-4e3f-97f5-9a9a15fd34b1", List.of("Attack!"));

      // -- Vulnerabilities --
      assertThat(createdScenario.getSecurityCoverage().getVulnerabilitiesRefs()).hasSize(1);

      StixRefToExternalRef stixRefVuln =
          new StixRefToExternalRef(
              "vulnerability--de1172d3-a3e8-51a8-9014-30e572f3b975", List.of(CVE_2023_48788));

      assertTrue(
          createdScenario
              .getSecurityCoverage()
              .getAttackPatternRefs()
              .containsAll(List.of(stixRef1, stixRef2, stixRef3)));
      assertThat(createdScenario.getSecurityCoverage().getVulnerabilitiesRefs())
          .containsAll(List.of(stixRefVuln));
      assertThat(createdScenario.getSecurityCoverage().getContent()).isNotBlank();
      assertThat(createdScenario.getTypeAffinity()).isEqualTo("Endpoint");

      // -- ASSERT Injects --
      Set<Inject> injects = injectRepository.findByScenarioId(scenarioId);
      assertThat(injects).hasSize(4);
    }

    @Test
    @DisplayName("Should set type affinity null when absent from stix")
    void shouldSetTypeAffinityNullWhenAbsentFromStix() throws Exception {
      JsonNode updated = deleteStixObjectField(stixSecurityCoverage, STIX_TYPE_AFFINITY);

      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();

      assertThat(createdScenario.getTypeAffinity()).isNull();
    }

    @Test
    @DisplayName("Should update type affinity when changed")
    void shouldUpdateTypeAffinityWhenChanged() throws Exception {
      // create once
      getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));

      JsonNode updated =
          updateStixObjectField(stixSecurityCoverage, STIX_TYPE_AFFINITY, "New value", null, 0);
      updated =
          updateStixObjectField(
              updated,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // should update
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();

      assertThat(createdScenario.getTypeAffinity()).isEqualTo("New value");
    }

    @Test
    @DisplayName(
        "Should create scenario with 1 injects with 3 assets when contract has no field asset group but asset")
    void shouldCreateScenarioWithOneInjectWithThreeEndpointsWhenContractHasNotAssetGroupField()
        throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns, STIX_PLATFORMS_AFFINITY, null, List.of("windows"), 0);

      tagRuleComposer
          .forTagRule(TagRuleFixture.createDefaultTagRule())
          .withTag(
              tagComposer.forTag(TagFixture.getTagWithText(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME)))
          .withAssetGroup(
              assetGroupComposer
                  .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("windows asset group"))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint())))
          .persist();

      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      Inject inject = injects.stream().findFirst().get();
      assertThat(inject.getAssets()).hasSize(3);
      assertThat(inject.getAssetGroups()).isEmpty();
    }

    @Test
    @DisplayName(
        "Should create scenario with 1 injects with 1 asset group when contract has field asset group")
    void shouldCreateScenarioWithOneInjectWithOneAssetGroupWhenContractHasAssetGroupField()
        throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns, STIX_PLATFORMS_AFFINITY, null, List.of("windows"), 0);

      tagRuleComposer
          .forTagRule(TagRuleFixture.createDefaultTagRule())
          .withTag(
              tagComposer.forTag(TagFixture.getTagWithText(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME)))
          .withAssetGroup(
              assetGroupComposer
                  .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("windows asset group"))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint())))
          .persist();
      updated =
          updateStixObjectField(updated, StixConstants.STIX_NAME, "CVE-2025-56786", emptyList(), 1);
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      Inject inject = injects.stream().findFirst().get();
      assertThat(inject.getAssets()).isEmpty();
      assertThat(inject.getAssetGroups()).hasSize(1);
    }

    @Test
    @DisplayName(
        "Should create scenario with 1 inject for vulnerability when no asset group is present")
    void shouldCreateScenarioWithOneInjectWhenNoAssetGroupsExist() throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns,
              CommonProperties.LABELS.toString(),
              null,
              List.of("no-asset-groups"),
              0);
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      Inject inject = injects.stream().findFirst().get();
      assertThat(inject.getAssets()).isEmpty();
      assertThat(inject.getAssetGroups()).isEmpty();
    }

    @Test
    @DisplayName("Should create scenario with 1 inject when platforms affinity are no defined")
    void shouldCreateScenarioWithOneInjectWhenPlatformsAffinityAreNotDefined() throws Exception {
      String scenarioId =
          getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverageOnlyVulns));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      Inject inject = injects.stream().findFirst().get();
      assertThat(inject.getAssets()).isEmpty();
      assertThat(inject.getAssetGroups()).isEmpty();
    }

    @Test
    @DisplayName(
        "Should update scenario from same security coverage and keep same number inject when updated stix has the same attacks")
    void shouldUpdateScenarioAndKeepSameNumberInjectsWhenUpdatedStixHasSameAttacks()
        throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(4);

      entityManager.flush();
      entityManager.clear();

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Push same stix in order to check the number of created injects
      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");
      // ASSERT injects for updated stix
      injects = injectRepository.findByScenarioId(updatedScenario.getId());
      assertThat(injects).hasSize(4);
    }

    @Test
    @DisplayName(
        "Should update scenario from same security coverage but deleting injects when attack-objects are not defined in stix")
    void shouldUpdateScenarioAndDeleteInjectWhenStixNotContainsAttacks() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(4);

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageWithoutTtps,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Push stix without object type attack-pattern
      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ -- UPDATED");

      // ASSERT injects for updated stix
      injects = injectRepository.findByScenarioId(updatedScenario.getId());
      assertThat(injects).hasSize(1); // After update with only one object type vulnerability
      Inject inject = injects.stream().findFirst().get();
      assertTrue(inject.getTitle().contains("[CVE-2023-48788]"));
      assertTrue(
          inject
              .getDescription()
              .contains(
                  "This placeholder is disabled because the Vulnerability CVE-2023-48788 is"
                      + " currently not covered: no affected product or version range is stored"
                      + " for it (the NVD collector sends them)."));
    }

    @Test
    @DisplayName(
        "Should update scenario from same security coverage but deleting injects when vulnerabilities are not defined in stix")
    void shouldUpdateScenarioAndDeleteInjectWhenStixNotContainsVulnerabilities() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(4);

      entityManager.flush();
      entityManager.clear();

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageWithoutVulns,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Push stix without object type attack-pattern
      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ -- UPDATED");

      // ASSERT injects for updated stix
      injects = injectRepository.findByScenarioId(updatedScenario.getId());
      assertThat(injects).hasSize(1); // After update with only one object type vulnerability
      Inject inject = injects.stream().findFirst().get();
      assertTrue(inject.getTitle().contains("[T1003]"));
      assertTrue(
          inject
              .getDescription()
              .contains(
                  "This placeholder is disabled because the Attack Pattern T1003 is currently not covered. "
                      + "Please create the payloads for platform [any platform] and architecture [any architecture]."));
    }

    @Test
    @DisplayName(
        "Should update scenario from same security coverage but deleting injects when none objects are not defined in stix")
    void shouldUpdateScenarioAndDeleteInjectWhenStixNotContainsOtherObjects() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(4);

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageWithoutObjects,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Push stix without object type attack-pattern
      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getName())
          .isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ -- UPDATED");

      // ASSERT injects for updated stix
      injects = injectRepository.findByScenarioId(updatedScenario.getId());
      assertThat(injects).isEmpty();
    }

    @Test
    @DisplayName("Should not update existing injects when some target is removed")
    void shouldNotUpdateInjectsWhenSomeTargetIsRemoved() throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns, STIX_PLATFORMS_AFFINITY, null, List.of("windows"), 0);

      tagRuleComposer
          .forTagRule(TagRuleFixture.createDefaultTagRule())
          .withTag(
              tagComposer.forTag(TagFixture.getTagWithText(Tag.SECURITY_COVERAGE_WINDOWS_TAG_NAME)))
          .withAssetGroup(
              assetGroupComposer
                  .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("windows asset group"))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint()))
                  .withAsset(endpointComposer.forEndpoint(EndpointFixture.createEndpoint())))
          .persist();
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(scenario.getName()).isEqualTo("Security Coverage Q3 2025 - Threat Report XYZ");

      Set<Inject> injects = injectRepository.findByScenarioId(scenario.getId());
      assertThat(injects).hasSize(1);
      assertThat(injects.stream().findFirst().get().getAssets()).hasSize(3);

      updated =
          updateStixObjectField(
              updated, CommonProperties.LABELS.toString(), null, List.of("empty-asset-groups"), 0);
      updated =
          updateStixObjectField(
              updated,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      injects = injectRepository.findByScenarioId(scenario.getId());
      assertThat(injects).hasSize(1);
      assertThat(injects.stream().findFirst().get().getAssets()).hasSize(3);
    }

    @Test
    @DisplayName("Should normalise tag names from platform affinity")
    void shouldNormaliseTagNamesFromPlatformAffinity() throws Exception {
      String platformName = "Platform Name";
      // create a tag for the security coverage
      tagComposer
          .forTag(TagFixture.getTagWithText("security coverage: %s".formatted(platformName)))
          .persist();

      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns,
              STIX_PLATFORMS_AFFINITY,
              null,
              List.of(platformName),
              0);

      assertThatNoException()
          .isThrownBy(() -> getScenarioIdResponse(mapper.writeValueAsString(updated)));
    }

    @Test
    @DisplayName("Should not update existing injects when more targets are added")
    void shouldNotUpdateInjectsWhenTargetsAreAdded() throws Exception {
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverageOnlyVulns,
              CommonProperties.LABELS.toString(),
              null,
              List.of("empty-asset-groups"),
              0);
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      Set<Inject> injects = injectRepository.findByScenarioId(scenario.getId());
      assertThat(injects).hasSize(1);

      Inject inject = injects.stream().findFirst().get();
      assertThat(inject.getAssets()).isEmpty();

      updated =
          updateStixObjectField(
              updated, CommonProperties.LABELS.toString(), null, List.of("coverage"), 0);
      updated =
          updateStixObjectField(
              updated,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      injects = injectRepository.findByScenarioId(scenario.getId());
      assertThat(injects).hasSize(1);
      assertThat(
              injects.stream()
                  .filter(updatedInject -> updatedInject.getId().equals(inject.getId()))
                  .flatMap(i -> i.getAssets().stream())
                  .toList())
          .isEmpty();
    }

    @Test
    @DisplayName("Should update security coverage stix modified")
    void shouldUpdateSecurityCoverageStixModified() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getSecurityCoverage().getStixModified())
          .isEqualTo("2025-12-31T14:00:00Z");

      String modifiedDateForTesting = Instant.now().toString();
      JsonNode updated =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              modifiedDateForTesting,
              emptyList(),
              0);
      scenarioId = getScenarioIdResponse(mapper.writeValueAsString(updated));
      Scenario updatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(updatedScenario.getSecurityCoverage().getStixModified())
          .isEqualTo(modifiedDateForTesting);
    }

    @Test
    @DisplayName("Should not remove security coverage even if scenario is deleted")
    void shouldExistSecurityCoverage() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      entityManager.clear();
      Scenario scenario = scenarioRepository.findById(scenarioId).orElseThrow();
      String securityCoverageId = scenario.getSecurityCoverage().getId();
      entityManager.clear();
      scenarioRepository.deleteById(scenarioId);
      entityManager.clear();
      assertThat(
              securityCoverageRepository.findAllByExternalIdAndTenantId(
                  securityCoverageId, scenario.getTenant().getId()))
          .isNotNull();
    }

    @Test
    @DisplayName("Should not duplicate security coverage reference when scenario is duplicated")
    @WithMockUser(withCapabilities = {Capability.MANAGE_STIX_BUNDLE, Capability.MANAGE_ASSESSMENT})
    void shouldNotDuplicatedReferenceSecurityCoverage() throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(stixSecurityCoverage));
      String duplicated =
          mvc.perform(
                  post(SCENARIO_URI + "/" + scenarioId)
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      scenarioId = JsonPath.read(duplicated, "$.scenario_id");
      Scenario duplicatedScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(duplicatedScenario.getSecurityCoverage()).isNull();
    }

    @Test
    @DisplayName("Should create scenario with domain resolution injects")
    void shouldCreateScenarioWithDomainNameResolutionInjects() throws Exception {
      String createdResponse =
          mvc.perform(
                  processBundleRequest(
                      mapper.writeValueAsString(stixSecurityCoverageWithDomainName)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String scenarioId = JsonPath.read(createdResponse, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName()).isEqualTo("test domain name");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(7);
      assertThat(injects)
          .anyMatch(
              inject ->
                  inject.getPayload().isPresent()
                      && inject.getPayload().get() instanceof DnsResolution);
    }

    @Test
    @DisplayName("Should create scenario with drop file injects")
    void shouldCreateScenarioWithDropFileInjects() throws Exception {
      // PREPARE
      byte[] fileContent =
          getClass().getResourceAsStream("/stix-bundles/artifact-file-test.txt").readAllBytes();

      mockServer
          .when(
              request()
                  .withMethod("GET")
                  .withPath(
                      "/%2Fstorage%2Fget%2Fimport%2FArtifact%2Fc0cbb7ff-5a68-47cb-8db6-3da247d8d6cf%2Fartifact-file-test.txt")
                  .withHeader("Authorization", "Bearer .*"))
          .respond(response().withStatusCode(200).withBody(fileContent));

      // EXECUTE
      String createdResponse =
          mvc.perform(
                  processBundleRequest(mapper.writeValueAsString(stixSecurityCoverageWithArtifact)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // VERIFY
      String scenarioId = JsonPath.read(createdResponse, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName()).isEqualTo("test artifacts");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      assertThat(injects)
          .anyMatch(
              inject ->
                  inject.getPayload().isPresent()
                      && inject.getPayload().get() instanceof FileDrop
                      && "artifact-file-test.txt"
                          .equals(
                              ((FileDrop) inject.getPayload().get()).getFileDropFile().getName()));
      Document fileDropDocument =
          ((FileDrop) injects.iterator().next().getPayload().orElseThrow()).getFileDropFile();
      assertThat(documentRepository.findById(fileDropDocument.getId()).orElseThrow().getScenarios())
          .extracting(Scenario::getId)
          .contains(createdScenario.getId());
    }

    @Test
    @DisplayName("Should create scenario with placeholder drop file injects")
    void shouldCreateScenarioWithPlaceholderDropFileInjects() throws Exception {
      // PREPARE
      mockServer
          .when(
              request()
                  .withMethod("GET")
                  .withPath(
                      "/%2Fstorage%2Fget%2Fimport%2FArtifact%2Fc0cbb7ff-5a68-47cb-8db6-3da247d8d6cf%2Fartifact-file-test2.txt")
                  .withHeader("Authorization", "Bearer .*"))
          .respond(response().withStatusCode(404));

      // EXECUTE
      String createdResponse =
          mvc.perform(
                  processBundleRequest(
                      mapper.writeValueAsString(stixSecurityCoverageWithFailingArtifact)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // VERIFY
      String scenarioId = JsonPath.read(createdResponse, "$.scenarioId");
      Scenario createdScenario = scenarioRepository.findById(scenarioId).orElseThrow();
      assertThat(createdScenario.getName()).isEqualTo("test failing artifacts");

      Set<Inject> injects = injectRepository.findByScenarioId(createdScenario.getId());
      assertThat(injects).hasSize(1);
      assertEquals(injects.iterator().next().getTitle(), "[artifact-file-test2.txt] Placeholder");
    }

    @Test
    @DisplayName(
        "Should build nothing and acknowledge the work when the coverage is in an OpenCTI draft")
    void shouldBuildNothingWhenSecurityCoverageIsInOpenCtiDraft() throws Exception {
      // PREPARE
      JsonNode draftEvent = stixSecurityCoverage.deepCopy();
      ObjectNode internal = (ObjectNode) draftEvent.path("internal");
      internal.put("draft_id", "8f1c1b52-0a3c-4c6f-9a55-2d0f3f1f7a10");
      internal.put("trigger", "create");
      long scenariosBefore = scenarioRepository.count();
      long coveragesBefore = securityCoverageRepository.count();
      long injectsBefore = injectRepository.count();

      // EXECUTE
      String response =
          mvc.perform(processBundleRequest(mapper.writeValueAsString(draftEvent)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // VERIFY
      JsonNode report = mapper.readTree(response);
      assertThat(report.path("scenarioId").isNull() || report.path("scenarioId").isMissingNode())
          .isTrue();
      assertThat(report.path("importSummary").asText()).isEqualTo(StixApi.DRAFT_SKIPPED_MESSAGE);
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
      JsonNode liveEvent = stixSecurityCoverage.deepCopy();
      ObjectNode internal = (ObjectNode) liveEvent.path("internal");
      internal.put("draft_id", "");
      internal.put("trigger", "create");

      // EXECUTE
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(liveEvent));

      // VERIFY
      assertThat(scenarioRepository.findById(scenarioId)).isPresent();
      assertThat(injectRepository.findByScenarioId(scenarioId)).isNotEmpty();
    }
  }

  @Nested
  @DisplayName("SOC approval of imported scenarios")
  class SocApprovalOfImportedScenarios {

    /** {@code isFeatureEnabled} is cached: a stub on the spy is not read otherwise. */
    @AfterEach
    void evictCachedFlag() {
      cacheManager.getCache("global").evict(PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS);
    }

    private void givenLicense(boolean license) {
      doReturn(license).when(licenseCacheManager).isEnterpriseEditionActive();
    }

    private void givenRuleTurnedOnIn(String tenantId) {
      settingRepository.save(SettingFixture.getSocApprovalSetting(tenantId, true));
      entityManager.flush();
    }

    private String requestTenantId() {
      return tenantUri("{tenantId}");
    }

    private JsonNode withAutoEnrichmentDisable(JsonNode rootNode, boolean disabled)
        throws JsonProcessingException {
      JsonNode stixTextNode = rootNode.path("event").path("stix_objects");
      ObjectNode stixNode = (ObjectNode) mapper.readTree(stixTextNode.asText());
      ((ObjectNode) stixNode.path("objects").get(0))
          .put(CommonProperties.AUTO_ENRICHMENT_DISABLE.toString(), disabled);
      ((ObjectNode) rootNode.path("event"))
          .put("stix_objects", mapper.writeValueAsString(stixNode));
      return rootNode;
    }

    private Scenario importScenario(JsonNode bundle) throws Exception {
      String scenarioId = getScenarioIdResponse(mapper.writeValueAsString(bundle));
      entityManager.flush();
      entityManager.clear();
      return scenarioRepository.findById(scenarioId).orElseThrow();
    }

    @ParameterizedTest(name = "auto_enrichment_disable = {0}")
    @NullSource
    @ValueSource(booleans = false)
    @DisplayName("given the rule on and an automatic coverage should create the scenario waiting")
    void given_ruleOnAndAutomaticCoverage_should_createTheScenarioWaiting(
        Boolean autoEnrichmentDisable) throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());
      JsonNode bundle =
          autoEnrichmentDisable == null
              ? stixSecurityCoverage
              : withAutoEnrichmentDisable(stixSecurityCoverage, autoEnrichmentDisable);

      // Act
      Scenario scenario = importScenario(bundle);

      // Assert
      assertThat(scenario.isAwaitingApproval()).isTrue();
      assertThat(scenario.getRecurrence()).isNotNull();
      assertThat(scenario.getRecurrenceStart()).isNotNull();
    }

    @Test
    @DisplayName(
        "given the rule on and the feature flag off should create the scenario not waiting")
    void given_ruleOnAndFlagOff_should_createTheScenarioNotWaiting() throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());
      doReturn(false)
          .when(AopTestUtils.<PreviewFeatureService>getUltimateTargetObject(previewFeatureService))
          .isFeatureEnabled(PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS);
      evictCachedFlag();

      // Act
      Scenario scenario = importScenario(stixSecurityCoverage);

      // Assert
      assertThat(scenario.isAwaitingApproval()).isFalse();
    }

    @Test
    @DisplayName("given the rule never turned on should create the scenario not waiting")
    void given_ruleNeverTurnedOn_should_createTheScenarioNotWaiting() throws Exception {
      // Arrange
      givenLicense(true);

      // Act
      Scenario scenario = importScenario(stixSecurityCoverage);

      // Assert
      assertThat(scenario.isAwaitingApproval()).isFalse();
    }

    @Test
    @DisplayName("given the rule on and a manual coverage should create the scenario not waiting")
    void given_ruleOnAndManualCoverage_should_createTheScenarioNotWaiting() throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());

      // Act
      Scenario scenario = importScenario(withAutoEnrichmentDisable(stixSecurityCoverage, true));

      // Assert
      assertThat(scenario.isAwaitingApproval()).isFalse();
    }

    @Test
    @DisplayName("given the rule on without license should create the scenario not waiting")
    void given_ruleOnWithoutLicense_should_createTheScenarioNotWaiting() throws Exception {
      // Arrange
      givenLicense(false);
      givenRuleTurnedOnIn(requestTenantId());

      // Act
      Scenario scenario = importScenario(stixSecurityCoverage);

      // Assert
      assertThat(scenario.isAwaitingApproval()).isFalse();
    }

    @Test
    @DisplayName(
        "given an OpenCTI update of a waiting scenario should keep it waiting with its schedule")
    void given_openCtiUpdateOfWaitingScenario_should_keepItWaitingWithItsSchedule()
        throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());
      Scenario waiting = importScenario(stixSecurityCoverage);
      givenLicense(false);
      JsonNode newerCoverage =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Act
      Scenario updated = importScenario(newerCoverage);

      // Assert
      assertThat(updated.getId()).isEqualTo(waiting.getId());
      assertThat(updated.isAwaitingApproval()).isTrue();
      assertThat(updated.getRecurrence()).isEqualTo(waiting.getRecurrence());
      assertThat(updated.getRecurrenceStart()).isEqualTo(waiting.getRecurrenceStart());
      assertThat(updated.getRecurrenceEnd()).isEqualTo(waiting.getRecurrenceEnd());
    }

    @Test
    @DisplayName(
        "given an OpenCTI update of a scenario not waiting with the rule on should keep it not"
            + " waiting")
    void given_openCtiUpdateOfScenarioNotWaitingWithRuleOn_should_keepItNotWaiting()
        throws Exception {
      // Arrange
      givenLicense(true);
      Scenario notWaiting = importScenario(stixSecurityCoverage);
      givenRuleTurnedOnIn(requestTenantId());
      JsonNode newerCoverage =
          updateStixObjectField(
              stixSecurityCoverage,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Act
      Scenario updated = importScenario(newerCoverage);

      // Assert
      assertThat(updated.getId()).isEqualTo(notWaiting.getId());
      assertThat(updated.isAwaitingApproval()).isFalse();
    }

    @Test
    @DisplayName(
        "given an OpenCTI update adding a periodicity to a waiting scenario should not schedule it")
    void given_openCtiUpdateAddingPeriodicityToWaitingScenario_should_notScheduleIt()
        throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());
      Scenario waiting = importScenario(deleteStixObjectField(stixSecurityCoverage, "periodicity"));
      JsonNode coverageWithPeriodicity =
          updateStixObjectField(stixSecurityCoverage, "periodicity", "P1D", emptyList(), 0);
      JsonNode newerCoverage =
          updateStixObjectField(
              coverageWithPeriodicity,
              CommonProperties.MODIFIED.toString(),
              Instant.now().toString(),
              emptyList(),
              0);

      // Act
      Scenario updated = importScenario(newerCoverage);

      // Assert
      assertThat(waiting.getRecurrence()).isNull();
      assertThat(updated.getId()).isEqualTo(waiting.getId());
      assertThat(updated.isAwaitingApproval()).isTrue();
      assertThat(updated.getRecurrence()).isNull();
      assertThat(updated.getRecurrenceStart()).isNull();
    }

    @Test
    @WithMockUser(withCapabilities = {Capability.MANAGE_STIX_BUNDLE, Capability.MANAGE_ASSESSMENT})
    @DisplayName(
        "given a scenario update sending the waiting flag should keep the scenario waiting")
    void given_scenarioUpdateSendingTheWaitingFlag_should_keepTheScenarioWaiting()
        throws Exception {
      // Arrange
      givenLicense(true);
      givenRuleTurnedOnIn(requestTenantId());
      Scenario waiting = importScenario(stixSecurityCoverage);
      ObjectNode input = mapper.createObjectNode();
      input.put("scenario_name", waiting.getName());
      input.put(AWAITING_APPROVAL, false);

      // Act
      mvc.perform(
              put(SCENARIO_URI + "/" + waiting.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(mapper.writeValueAsString(input))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(scenarioRepository.findById(waiting.getId()).orElseThrow().isAwaitingApproval())
          .isTrue();
    }

    @Test
    @DisplayName("given the rule on in another tenant only should create the scenario not waiting")
    void given_ruleOnInAnotherTenantOnly_should_createTheScenarioNotWaiting() throws Exception {
      // Arrange
      givenLicense(true);
      String requestTenantId = requestTenantId();
      Tenant otherTenant = tenantIsolationTestHelper.createTenant("soc-approval-other");
      givenRuleTurnedOnIn(otherTenant.getId());
      tenantIsolationTestHelper.detachCurrentUserFromTenant(otherTenant.getId());

      // Act
      Scenario scenario = importScenario(stixSecurityCoverage);

      // Assert
      assertThat(scenario.getTenant().getId()).isEqualTo(requestTenantId);
      assertThat(scenario.isAwaitingApproval()).isFalse();
    }
  }

  private String getScenarioIdResponse(String content) throws Exception {
    String response =
        mvc.perform(processBundleRequest(content))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(response).isNotBlank();
    return JsonPath.read(response, "$.scenarioId");
  }

  private MockHttpServletRequestBuilder processBundleRequest(String content) {
    return post(tenantUri("/api/tenants/{tenantId}/stix/process-bundle"))
        .contentType(MediaType.APPLICATION_JSON)
        .content(content)
        .with(csrf());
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

    return rootNode;
  }

  private JsonNode deleteStixObjectField(JsonNode rootNode, String fieldName)
      throws JsonProcessingException {
    JsonNode stixTextNode = rootNode.path("event").path("stix_objects");
    ObjectNode stixNode = (ObjectNode) mapper.readTree(stixTextNode.asText());
    JsonNode objectsNode = stixNode.path("objects");
    if (!objectsNode.isArray() || objectsNode.isEmpty()) {
      return rootNode;
    }

    ObjectNode objectNode = (ObjectNode) objectsNode.get(0);

    objectNode.remove(fieldName);
    ((ObjectNode) rootNode.path("event")).put("stix_objects", mapper.writeValueAsString(stixNode));

    return rootNode;
  }

  private JsonNode updateStixObjectField(
      JsonNode rootNode, String fieldName, String newValue, List<String> newValues, int index)
      throws JsonProcessingException {
    JsonNode stixTextNode = rootNode.path("event").path("stix_objects");
    ObjectNode stixNode = (ObjectNode) mapper.readTree(stixTextNode.asText());

    JsonNode objectsNode = stixNode.path("objects");
    if (!objectsNode.isArray() || objectsNode.isEmpty()) {
      return rootNode;
    }

    ObjectNode objectNode = (ObjectNode) objectsNode.get(index);

    if (newValues != null && !newValues.isEmpty()) {
      ArrayNode arrayNode = mapper.createArrayNode();
      newValues.forEach(arrayNode::add);
      objectNode.set(fieldName, arrayNode);
    } else if (newValue != null) {
      objectNode.put(fieldName, newValue);
    }

    ((ObjectNode) rootNode.path("event")).put("stix_objects", mapper.writeValueAsString(stixNode));

    return rootNode;
  }
}

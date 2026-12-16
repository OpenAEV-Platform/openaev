package io.openaev.service.stix;

import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAsset;
import static io.openaev.injector_contract.InjectorContractContentUtilsTest.createContentWithFieldAssetGroup;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockserver.configuration.Configuration;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.socket.PortFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(autoJoinDefaultTenant = true, withCapabilities = Capability.MANAGE_STIX_BUNDLE)
public class StixBundleQueueServiceTest extends IntegrationTest {
  public static final String T_1531 = "T1531";
  public static final String T_1003 = "T1003";

  private final String stixSecurityCoverageFilePath =
      "src/test/resources/stix-bundles/security-coverage.json";

  @Autowired private StixBundleQueueService stixBundleQueueService;
  @Autowired private StixBundleQueueItemRepository stixBundleQueueItemRepository;
  @Autowired private StixBundleQueueItemComposer stixBundleQueueItemComposer;
  @Autowired private EntityManager entityManager;
  @Autowired private ObjectMapper mapper;
  @Autowired private TestUserHolder testUserHolder;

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
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectorContractFixture injectorContractFixture;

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
  static void after() {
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

  @Test
  @DisplayName("Item is enqueued")
  void itemIsEnqueued() {
    String rawStixBundle = "fake stix bundle";

    // act
    StixBundleQueueItem item =
        stixBundleQueueService.enqueueRawStixBundle(
            rawStixBundle, Tenant.DEFAULT_TENANT_UUID, testUserHolder.get());

    // assert
    assertThat(stixBundleQueueItemRepository.findById(item.getId()))
        .isPresent()
        .get()
        .isEqualTo(item);
  }

  @Test
  @DisplayName("When unparseable contents, set item in error and skip")
  void whenUnparseableContents_setItemInErrorAndSkip() {
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    StixBundleQueueItemComposer.Composer stixBundleQueueItemWrapper =
        stixBundleQueueItemComposer
            .forStixBundleQueueItem(
                StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
                    "{}", tenantId, testUserHolder.get()))
            .persist();

    stixBundleQueueService.popAndProcessQueuedBundleInTenant(tenantId);

    entityManager.flush();
    entityManager.refresh(stixBundleQueueItemWrapper.get());

    assertThat(stixBundleQueueItemWrapper.get().getProcessingStatus())
        .isEqualTo(StixBundleQueueItemProcessingStatus.ERROR);
  }

  @Test
  @DisplayName("When bundle processing fails, set item in error")
  void given_bundleProcessingFails_should_setItemInError() throws IOException {
    // Arrange
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    CTIEvent eventWithoutCoverage = loadJsonWithStixObjects(stixSecurityCoverageFilePath);
    eventWithoutCoverage
        .getEvent()
        .setStixObjects("{\"type\": \"bundle\", \"id\": \"bundle--1234\", \"objects\": []}");
    StixBundleQueueItemComposer.Composer stixBundleQueueItemWrapper =
        stixBundleQueueItemComposer
            .forStixBundleQueueItem(
                StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
                    mapper.writeValueAsString(eventWithoutCoverage),
                    tenantId,
                    testUserHolder.get()))
            .persist();

    // Act
    stixBundleQueueService.popAndProcessQueuedBundleInTenant(tenantId);

    // Assert
    entityManager.flush();
    entityManager.refresh(stixBundleQueueItemWrapper.get());
    assertThat(stixBundleQueueItemWrapper.get().getProcessingStatus())
        .isEqualTo(StixBundleQueueItemProcessingStatus.ERROR);
  }

  @Test
  @DisplayName("When no item is pending, process nothing")
  void given_noPendingItem_should_processNothing() throws IOException {
    // Arrange
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    StixBundleQueueItem processedItem =
        StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
            mapper.writeValueAsString(loadJsonWithStixObjects(stixSecurityCoverageFilePath)),
            tenantId,
            testUserHolder.get());
    processedItem.setProcessingStatus(StixBundleQueueItemProcessingStatus.PROCESSED);
    StixBundleQueueItemComposer.Composer stixBundleQueueItemWrapper =
        stixBundleQueueItemComposer.forStixBundleQueueItem(processedItem).persist();

    // Act
    stixBundleQueueService.popAndProcessQueuedBundleInTenant(tenantId);

    // Assert
    entityManager.flush();
    entityManager.refresh(stixBundleQueueItemWrapper.get());
    assertThat(stixBundleQueueItemWrapper.get().getLastProcessedAt()).isNull();
  }

  @Test
  @DisplayName("Delete only the items processed or in error before the threshold")
  void given_itemsOfEveryStatusAndDate_should_deleteOnlyFinishedItemsProcessedBeforeThreshold() {
    // Arrange
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    Instant processedBefore = Instant.now().minus(Duration.ofHours(24));
    Instant beforeThreshold = processedBefore.minus(Duration.ofHours(1));
    Instant afterThreshold = processedBefore.plus(Duration.ofHours(1));
    StixBundleQueueItem processedBeforeThreshold =
        persistItem(StixBundleQueueItemProcessingStatus.PROCESSED, beforeThreshold, tenantId);
    StixBundleQueueItem inErrorBeforeThreshold =
        persistItem(StixBundleQueueItemProcessingStatus.ERROR, beforeThreshold, tenantId);
    StixBundleQueueItem processedAfterThreshold =
        persistItem(StixBundleQueueItemProcessingStatus.PROCESSED, afterThreshold, tenantId);
    StixBundleQueueItem pendingBeforeThreshold =
        persistItem(StixBundleQueueItemProcessingStatus.PENDING, beforeThreshold, tenantId);
    StixBundleQueueItem toRetryBeforeThreshold =
        persistItem(StixBundleQueueItemProcessingStatus.RETRY, beforeThreshold, tenantId);

    // Act
    long deleted = stixBundleQueueService.deleteItemsProcessedBefore(tenantId, processedBefore);

    // Assert
    entityManager.flush();
    entityManager.clear();
    assertThat(deleted).isEqualTo(2);
    assertThat(stixBundleQueueItemRepository.findById(processedBeforeThreshold.getId())).isEmpty();
    assertThat(stixBundleQueueItemRepository.findById(inErrorBeforeThreshold.getId())).isEmpty();
    assertThat(stixBundleQueueItemRepository.findById(processedAfterThreshold.getId())).isPresent();
    assertThat(stixBundleQueueItemRepository.findById(pendingBeforeThreshold.getId())).isPresent();
    assertThat(stixBundleQueueItemRepository.findById(toRetryBeforeThreshold.getId())).isPresent();
  }

  private StixBundleQueueItem persistItem(
      StixBundleQueueItemProcessingStatus status, Instant lastProcessedAt, String tenantId) {
    StixBundleQueueItem item =
        StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
            "{}", tenantId, testUserHolder.get());
    item.setProcessingStatus(status);
    item.setLastProcessedAt(lastProcessedAt);
    return stixBundleQueueItemComposer.forStixBundleQueueItem(item).persist().get();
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

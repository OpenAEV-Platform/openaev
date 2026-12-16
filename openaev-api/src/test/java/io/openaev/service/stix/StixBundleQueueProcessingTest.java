package io.openaev.service.stix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.SecurityCoverage;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.SecurityCoverageRepository;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.StixBundleQueueItemFixture;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.StixBundleQueueItemComposer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockserver.configuration.Configuration;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.socket.PortFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

/**
 * Deliberately NOT {@code @Transactional}: each bundle is processed in a transaction of its own,
 * which sees only committed rows, and the status is saved when the job's transaction commits. The
 * rows the tests create are committed, then removed after each test.
 */
@DisplayName("STIX bundle queue: processing in a transaction of its own")
class StixBundleQueueProcessingTest extends IntegrationTest {

  private static final String STIX_SECURITY_COVERAGE_FILE_PATH =
      "src/test/resources/stix-bundles/security-coverage.json";
  private static final String STIX_SECURITY_COVERAGE_ID =
      "security-coverage--4c3b91e2-3b47-4f84-b2e6-d27e3f0581c1";
  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private StixBundleQueueService stixBundleQueueService;
  @Autowired private TenantScopedJobRunner tenantScopedJobRunner;
  @Autowired private StixBundleQueueItemComposer stixBundleQueueItemComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private StixBundleQueueItemRepository stixBundleQueueItemRepository;
  @Autowired private SecurityCoverageRepository securityCoverageRepository;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private ObjectMapper mapper;
  @MockitoSpyBean private SecurityCoverageService securityCoverageService;

  private static ClientAndServer mockServer;

  private String securityCoverageExternalId;
  private StixBundleQueueItemComposer.Composer queueItemWrapper;

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    mockServer = new ClientAndServer(Configuration.configuration(), PortFactory.findFreePort());
    String tenantKey = "openaev.xtm.opencti." + TENANT_ID;
    registry.add(
        tenantKey + ".url", () -> String.format("http://localhost:%d/", mockServer.getLocalPort()));
    registry.add(tenantKey + ".enable", () -> "true");
    registry.add(tenantKey + ".token", () -> "test-token");
  }

  @AfterAll
  static void stopMockServer() {
    if (mockServer != null) {
      mockServer.stop();
    }
  }

  @BeforeEach
  void seedOnePendingItem() throws IOException {
    stixBundleQueueItemComposer.reset();
    injectorContractComposer.reset();
    // the placeholder contract of the scenario's injects: a built-in, kept after the test
    tenantScopedJobRunner.runInTenant(
        TENANT_ID,
        () ->
            injectorContractComposer
                .forInjectorContract(injectorContractFixture.getWellKnownSingleManualContract())
                .persist());
    // a coverage of its own per test: a bundle already processed would be refused as a duplicate
    securityCoverageExternalId = "security-coverage--" + UUID.randomUUID();
    String contents = loadCtiEventWithSecurityCoverageId(securityCoverageExternalId);
    User admin = userRepository.findById(User.ADMIN_UUID).orElseThrow();
    queueItemWrapper =
        stixBundleQueueItemComposer.forStixBundleQueueItem(
            StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
                contents, TENANT_ID, admin));
    tenantScopedJobRunner.runInTenant(TENANT_ID, queueItemWrapper::persist);
  }

  @AfterEach
  void cleanup() {
    tenantScopedJobRunner.runInTenant(
        TENANT_ID,
        () -> {
          for (SecurityCoverage coverage :
              securityCoverageRepository.findAllByExternalIdAndTenantId(
                  securityCoverageExternalId, TENANT_ID)) {
            securityCoverageRepository.delete(coverage);
            if (coverage.getScenario() != null) {
              scenarioRepository.delete(coverage.getScenario());
            }
          }
          stixBundleQueueItemRepository.deleteById(queueItemWrapper.get().getId());
        });
  }

  @Test
  @DisplayName("Should save the item as processed when the processing succeeds")
  void given_processingSucceeds_should_saveItemAsProcessed() {
    // Act
    processQueue();

    // Assert
    assertThat(fetchQueueItem().getProcessingStatus())
        .isEqualTo(StixBundleQueueItemProcessingStatus.PROCESSED);
  }

  @Test
  @DisplayName("Should save the item in error when the processing rolls its transaction back")
  void given_processingMarksTransactionRollbackOnly_should_saveItemInError() throws Exception {
    // Arrange: stubbed behind the proxy, so that the failure is thrown inside its transaction
    SecurityCoverageService spyBehindProxy =
        AopTestUtils.getUltimateTargetObject(securityCoverageService);
    doThrow(new IllegalStateException("processing failed"))
        .when(spyBehindProxy)
        .handleSecurityCoverageProcessing(any(), any(), any(), any(), any());

    // Act
    processQueue();

    // Assert
    StixBundleQueueItem item = fetchQueueItem();
    assertThat(item.getProcessingStatus()).isEqualTo(StixBundleQueueItemProcessingStatus.ERROR);
    assertThat(item.getLastProcessedAt()).isNotNull();
  }

  private void processQueue() {
    tenantScopedJobRunner.runInTenant(
        TENANT_ID, () -> stixBundleQueueService.popAndProcessQueuedBundleInTenant(TENANT_ID));
  }

  private StixBundleQueueItem fetchQueueItem() {
    return tenantScopedJobRunner.supplyInTenant(
        TENANT_ID,
        () -> stixBundleQueueItemRepository.findById(queueItemWrapper.get().getId()).orElseThrow());
  }

  private String loadCtiEventWithSecurityCoverageId(String securityCoverageId) throws IOException {
    String rawJson =
        Files.readString(Path.of(STIX_SECURITY_COVERAGE_FILE_PATH), StandardCharsets.UTF_8)
            .replace(STIX_SECURITY_COVERAGE_ID, securityCoverageId);
    JsonNode rootNode = mapper.readTree(rawJson);
    ObjectNode eventNode = (ObjectNode) rootNode.get("event");
    eventNode.put("stix_objects", mapper.writeValueAsString(eventNode.get("stix_objects")));
    return mapper.writeValueAsString(rootNode);
  }
}

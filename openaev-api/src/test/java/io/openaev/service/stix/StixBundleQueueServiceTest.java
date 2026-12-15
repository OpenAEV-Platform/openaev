package io.openaev.service.stix;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.utils.fixtures.StixBundleQueueItemFixture;
import io.openaev.utils.fixtures.composers.StixBundleQueueItemComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.AfterAll;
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
  private final String stixSecurityCoverageFilePath =
      "src/test/resources/stix-bundles/security-coverage.json";

  @Autowired private StixBundleQueueService stixBundleQueueService;
  @Autowired private StixBundleQueueItemRepository stixBundleQueueItemRepository;
  @Autowired private StixBundleQueueItemComposer stixBundleQueueItemComposer;
  @Autowired private EntityManager entityManager;
  @Autowired private ObjectMapper mapper;
  @Autowired private TestUserHolder testUserHolder;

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
  @DisplayName("When parseable contents, set item as processed")
  void whenParseableContents_setItemAsProcessed() throws IOException {
    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    StixBundleQueueItemComposer.Composer stixBundleQueueItemWrapper =
        stixBundleQueueItemComposer
            .forStixBundleQueueItem(
                StixBundleQueueItemFixture.getDefaultStixBundleQueueItemWithContentsAndTenant(
                    mapper.writeValueAsString(
                        loadJsonWithStixObjects(stixSecurityCoverageFilePath)),
                    tenantId,
                    testUserHolder.get()))
            .persist();

    stixBundleQueueService.popAndProcessQueuedBundleInTenant(tenantId);

    entityManager.flush();
    entityManager.refresh(stixBundleQueueItemWrapper.get());

    assertThat(stixBundleQueueItemWrapper.get().getProcessingStatus())
        .isEqualTo(StixBundleQueueItemProcessingStatus.PROCESSED);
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

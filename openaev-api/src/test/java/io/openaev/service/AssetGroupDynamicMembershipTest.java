package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.Endpoint;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutorFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.AssetGroupComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExecutorComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(PER_CLASS)
@WithMockUser(isAdmin = true)
@DisplayName("Dynamic asset group membership")
class AssetGroupDynamicMembershipTest extends IntegrationTest {

  @Autowired private AssetGroupService assetGroupService;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private ExecutorComposer executorComposer;
  @Autowired private ExecutorFixture executorFixture;
  @Autowired private AssetGroupComposer assetGroupComposer;

  private Endpoint windowsEndpoint;
  private AssetGroup windowsGroup;
  private AssetGroup linuxGroup;

  @BeforeEach
  void setUp() {
    endpointComposer.reset();
    agentComposer.reset();
    executorComposer.reset();
    assetGroupComposer.reset();
    windowsEndpoint =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint())
            .withAgent(
                agentComposer
                    .forAgent(AgentFixture.createDefaultAgentService())
                    .withExecutor(
                        executorComposer.forExecutor(executorFixture.getDefaultExecutor())))
            .persist()
            .get();
    windowsGroup = persistGroupOnPlatform("Windows hosts", Endpoint.PLATFORM_TYPE.Windows);
    linuxGroup = persistGroupOnPlatform("Linux hosts", Endpoint.PLATFORM_TYPE.Linux);
    entityManager.flush();
    entityManager.clear();
  }

  private AssetGroup persistGroupOnPlatform(String name, Endpoint.PLATFORM_TYPE platform) {
    return assetGroupComposer
        .forAssetGroup(AssetGroupFixture.createAssetGroupOnPlatform(name, platform))
        .persist()
        .get();
  }

  private record Loads<T>(T result, long endpoints, long agents) {}

  /** Runs the call with Hibernate statistics on, counting the endpoints and agents it loads. */
  private <T> Loads<T> countingLoads(Supplier<T> call) {
    Statistics stats =
        entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
    // The statistics belong to the session factory shared by every test: put them back as found
    boolean statisticsWereEnabled = stats.isStatisticsEnabled();
    stats.setStatisticsEnabled(true);
    try {
      stats.clear();
      T result = call.get();
      return new Loads<>(
          result,
          stats.getEntityStatistics(Endpoint.class.getName()).getLoadCount(),
          stats.getEntityStatistics(Agent.class.getName()).getLoadCount());
    } finally {
      stats.setStatisticsEnabled(statisticsWereEnabled);
    }
  }

  @Nested
  @DisplayName("Memberships of a set of assets")
  class MembershipsOfAssets {

    @Test
    @DisplayName("Resolves the matching dynamic groups without loading the endpoints")
    void given_endpointInADynamicGroup_should_resolveItsGroupsWithoutLoadingEndpoints() {
      // Act
      Loads<Map<String, Set<String>>> loads =
          countingLoads(
              () -> assetGroupService.assetGroupIdsByAssetId(List.of(windowsEndpoint.getId())));

      // Assert
      assertThat(loads.result().get(windowsEndpoint.getId()))
          .contains(windowsGroup.getId())
          .doesNotContain(linuxGroup.getId());
      assertThat(loads.endpoints()).isZero();
      assertThat(loads.agents()).isZero();
    }
  }

  @Nested
  @DisplayName("Groups of one asset")
  class GroupsOfOneAsset {

    @Test
    @DisplayName("Lists the dynamic groups whose filter matches the endpoint, and only those")
    void given_endpointMatchingOneOfTwoDynamicGroups_should_listOnlyTheMatchingGroup() {
      // Arrange
      Endpoint endpoint = entityManager.find(Endpoint.class, windowsEndpoint.getId());

      // Act
      Loads<List<AssetGroup>> loads =
          countingLoads(() -> assetGroupService.assetGroupsOfAsset(endpoint));

      // Assert
      assertThat(loads.result())
          .extracting(AssetGroup::getId)
          .contains(windowsGroup.getId())
          .doesNotContain(linuxGroup.getId());
      assertThat(loads.endpoints()).isZero();
      assertThat(loads.agents()).isZero();
    }
  }
}

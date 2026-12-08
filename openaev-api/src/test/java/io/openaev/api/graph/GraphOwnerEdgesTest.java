package io.openaev.api.graph;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.api.graph.dto.GraphEdgeOutput;
import io.openaev.api.graph.dto.GraphEdgeType;
import io.openaev.api.graph.dto.GraphNodeOutput;
import io.openaev.api.graph.dto.GraphNodeType;
import io.openaev.api.graph.dto.GraphOutput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.AssetOwnerRole;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/** The OWNED_BY and MANAGED_BY edges of the exploration graph, from the asset and back. */
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING")
@DisplayName("Exploration graph: asset owner edges")
class GraphOwnerEdgesTest extends IntegrationTest {

  @Autowired private GraphExplorationService service;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private TenantRepository tenantRepository;

  private List<String> scope;
  private Endpoint asset;
  private User person;
  private Team team;

  @BeforeEach
  void seed() {
    endpointComposer.reset();
    String tenant = Tenant.DEFAULT_TENANT_UUID;
    scope = List.of(tenant);
    tenantHelper.attachCurrentUserToTenant(tenant);

    asset =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint("graph-owned-" + UUID.randomUUID()))
            .persist()
            .get();
    person =
        UserFixture.getUser("Grace", "Owner", "graph-owner-" + UUID.randomUUID() + "@filigran.io");
    entityManager.persist(person);
    team = TeamFixture.createTeamWithName(null);
    entityManager.persist(team);
    entityManager.persist(owner(person.getId(), null, AssetOwnerRole.OWNED_BY));
    entityManager.persist(owner(null, team.getId(), AssetOwnerRole.MANAGED_BY));
    entityManager.flush();
    tenantRepository.addUserToTenant(person.getId(), tenant);
    entityManager.clear();
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenant));
  }

  @Nested
  @DisplayName("From the asset")
  class FromTheAsset {

    @Test
    @DisplayName("given an owning person and a managing team, should draw both edges")
    void given_personAndTeamOwners_should_drawBothEdges() {
      // Act
      GraphOutput out = ring(GraphNodeType.ASSET, asset.getId(), Set.of());

      // Assert
      assertThat(nodeIds(out))
          .contains(id(GraphNodeType.PERSON, person.getId()), id(GraphNodeType.TEAM, team.getId()));
      assertThat(edgeTypes(out)).contains(GraphEdgeType.OWNED_BY, GraphEdgeType.MANAGED_BY);
    }

    @Test
    @DisplayName("given a filter on OWNED_BY, should keep the person and drop the team")
    void given_ownedByFilter_should_keepOnlyThePerson() {
      // Act
      GraphOutput out = ring(GraphNodeType.ASSET, asset.getId(), Set.of(GraphEdgeType.OWNED_BY));

      // Assert
      assertThat(edgeTypes(out))
          .contains(GraphEdgeType.OWNED_BY)
          .doesNotContain(GraphEdgeType.MANAGED_BY);
      assertThat(nodeIds(out))
          .contains(id(GraphNodeType.PERSON, person.getId()))
          .doesNotContain(id(GraphNodeType.TEAM, team.getId()));
    }
  }

  @Nested
  @DisplayName("From the owner")
  class FromTheOwner {

    @Test
    @DisplayName("given a person owning an asset, should draw the asset back")
    void given_owningPerson_should_drawTheAsset() {
      // Act
      GraphOutput out = ring(GraphNodeType.PERSON, person.getId(), Set.of());

      // Assert
      assertThat(nodeIds(out)).contains(id(GraphNodeType.ASSET, asset.getId()));
      assertThat(edgeTypes(out)).contains(GraphEdgeType.OWNED_BY);
    }

    @Test
    @DisplayName("given a managing team, should draw the asset only when MANAGED_BY is asked")
    void given_managingTeam_should_drawTheAssetForItsRoleOnly() {
      // Act
      GraphOutput all = ring(GraphNodeType.TEAM, team.getId(), Set.of());
      GraphOutput ownedOnly =
          ring(GraphNodeType.TEAM, team.getId(), Set.of(GraphEdgeType.OWNED_BY));
      GraphOutput unrelated =
          ring(GraphNodeType.TEAM, team.getId(), Set.of(GraphEdgeType.MEMBER_OF));

      // Assert
      assertThat(nodeIds(all)).contains(id(GraphNodeType.ASSET, asset.getId()));
      assertThat(edgeTypes(all)).contains(GraphEdgeType.MANAGED_BY);
      assertThat(edgeTypes(ownedOnly)).doesNotContain(GraphEdgeType.MANAGED_BY);
      assertThat(nodeIds(ownedOnly)).doesNotContain(id(GraphNodeType.ASSET, asset.getId()));
      assertThat(edgeTypes(unrelated))
          .doesNotContain(GraphEdgeType.MANAGED_BY, GraphEdgeType.OWNED_BY);
    }
  }

  @Test
  @DisplayName("given each owner role, should map it to the edge of the same name")
  void given_eachOwnerRole_should_mapToItsEdge() {
    for (AssetOwnerRole role : AssetOwnerRole.values()) {
      assertThat(GraphEdgeType.of(role).name()).isEqualTo(role.name());
    }
  }

  private AssetOwner owner(String userId, String teamId, AssetOwnerRole role) {
    AssetOwner owner = new AssetOwner();
    owner.setId(UUID.randomUUID().toString());
    owner.setAssetId(asset.getId());
    owner.setUserId(userId);
    owner.setTeamId(teamId);
    owner.setRole(role);
    return owner;
  }

  private GraphOutput ring(GraphNodeType type, String id, Set<GraphEdgeType> only) {
    return service.neighbourhood(scope, type, id, only, 50, GraphVisibility.ALL);
  }

  private static String id(GraphNodeType type, String entityId) {
    return GraphNodeOutput.idOf(type, entityId);
  }

  private static List<String> nodeIds(GraphOutput out) {
    return out.nodes().stream().map(GraphNodeOutput::nodeId).toList();
  }

  private static List<GraphEdgeType> edgeTypes(GraphOutput out) {
    return out.edges().stream().map(GraphEdgeOutput::edgeType).toList();
  }
}

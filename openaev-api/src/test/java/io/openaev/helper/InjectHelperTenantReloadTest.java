package io.openaev.helper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.model.Tenant;
import io.openaev.execution.ExecutableInject;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The scheduler polls the injects to run across all tenants and runs each one in its own tenant.
 * Not {@code @Transactional}: the poll and the reload open their own transactions, as in
 * production, so the rows are committed in their tenants and removed with them.
 */
@WithMockUser(isAdmin = true)
@TestInstance(PER_CLASS)
@DisplayName("Inject to run reloaded in its own tenant")
class InjectHelperTenantReloadTest extends IntegrationTest {

  private record Seeded(String injectId, String endpointId, String agentId) {}

  private record SeededPlayers(String injectId, String memberId, String outsiderId) {}

  @Autowired private InjectHelper injectHelper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private EntityManager entityManager;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private UserRepository userRepository;

  private String injectTenantId;
  private String otherTenantId;
  // Users are platform rows: they are not removed with the tenants.
  private final List<String> createdUserIds = new ArrayList<>();

  @BeforeEach
  void createTheTenantsAndResetComposers() throws Exception {
    // Created here, not in @BeforeAll: tenant creation enrols the mock user, created per test
    if (injectTenantId == null) {
      injectTenantId = tenantHelper.createTenant("inject-reload-own").getId();
      otherTenantId = tenantHelper.createTenant("inject-reload-other").getId();
    }
    injectComposer.reset();
    injectStatusComposer.reset();
    endpointComposer.reset();
    agentComposer.reset();
    teamComposer.reset();
    userComposer.reset();
  }

  @AfterAll
  void deleteTheTenants() {
    tenantHelper.deleteCommittedTenants(injectTenantId, otherTenantId);
    userRepository.deleteAllById(createdUserIds);
  }

  @Nested
  @DisplayName("Agents of a directly targeted endpoint")
  class Agents {

    @Test
    @DisplayName(
        "given an endpoint that also carries an agent of another tenant should reload the inject"
            + " with its own tenant's agent only")
    void given_endpointWithAgentOfAnotherTenant_should_reloadWithOwnAgentOnly() {
      // Arrange
      Seeded seeded = seedAtomicTesting(ExecutionStatus.QUEUING);
      String foreignAgentId =
          inTenant(otherTenantId, () -> addInactiveAgent(seeded.endpointId(), otherTenantId));

      // Act
      List<InjectToRun> polled = injectHelper.getInjectsToRun();
      List<String> agentIds =
          inTenant(
              injectTenantId,
              () -> agentIdsOf(injectHelper.executableInject(seeded.injectId()).orElseThrow()));

      // Assert
      assertThat(polled)
          .filteredOn(injectToRun -> injectToRun.injectId().equals(seeded.injectId()))
          .singleElement()
          .extracting(InjectToRun::tenantId)
          .isEqualTo(injectTenantId);
      assertThat(agentIds).containsExactly(seeded.agentId()).doesNotContain(foreignAgentId);
    }
  }

  @Nested
  @DisplayName("Players of a targeted team")
  class Players {

    @Test
    @DisplayName(
        "given a team holding a user who is not a member of the inject's tenant should reach its"
            + " tenant members only")
    void given_teamPlayerOutsideInjectTenant_should_reachTenantMembersOnly() {
      // Arrange
      SeededPlayers seeded = seedAtomicTestingTargetingTeam();

      // Act
      List<String> reachedIds =
          inTenant(
              injectTenantId,
              () ->
                  injectHelper.executableInject(seeded.injectId()).orElseThrow().getUsers().stream()
                      .map(context -> context.getUser().getId())
                      .toList());

      // Assert
      assertThat(reachedIds).containsExactly(seeded.memberId()).doesNotContain(seeded.outsiderId());
    }
  }

  @Nested
  @DisplayName("Status at reload")
  class Status {

    @Test
    @DisplayName("given an inject started since the poll should not reload it")
    void given_injectStartedSincePoll_should_notReloadIt() {
      // Arrange
      Seeded seeded = seedAtomicTesting(ExecutionStatus.EXECUTING);

      // Act
      Optional<ExecutableInject> reloaded =
          inTenant(injectTenantId, () -> injectHelper.executableInject(seeded.injectId()));

      // Assert
      assertThat(reloaded).isEmpty();
    }
  }

  private Seeded seedAtomicTesting(ExecutionStatus statusName) {
    return inTenant(
        injectTenantId,
        () -> {
          InjectStatus status = new InjectStatus();
          status.setName(statusName);
          Tenant owner = new Tenant(injectTenantId);
          Agent agentEntity = AgentFixture.createDefaultAgentService();
          agentEntity.setTenant(owner);
          AgentComposer.Composer agent = agentComposer.forAgent(agentEntity);
          EndpointComposer.Composer endpoint =
              endpointComposer
                  .forEndpoint(EndpointFixture.createEndpoint())
                  .withTenant(owner)
                  .withAgent(agent);
          InjectComposer.Composer inject =
              injectComposer
                  .forInject(InjectFixture.getDefaultInject())
                  .withTenant(owner)
                  .withInjectStatus(injectStatusComposer.forInjectStatus(status))
                  .withEndpoint(endpoint)
                  .persist();
          return new Seeded(inject.get().getId(), endpoint.get().getId(), agent.get().getId());
        });
  }

  private SeededPlayers seedAtomicTestingTargetingTeam() {
    return inTenant(
        injectTenantId,
        () -> {
          InjectStatus status = new InjectStatus();
          status.setName(ExecutionStatus.QUEUING);
          UserComposer.Composer member = userComposer.forUser(uniqueUser("Member"));
          UserComposer.Composer outsider = userComposer.forUser(uniqueUser("Outsider"));
          TeamComposer.Composer team =
              teamComposer.forTeam(TeamFixture.getEmptyTeam()).withUser(member).withUser(outsider);
          InjectComposer.Composer inject =
              injectComposer
                  .forInject(InjectFixture.getDefaultInject())
                  .withInjectStatus(injectStatusComposer.forInjectStatus(status))
                  .withTeam(team)
                  .persist();
          String memberId = member.get().getId();
          String outsiderId = outsider.get().getId();
          createdUserIds.addAll(List.of(memberId, outsiderId));
          tenantHelper.attachUserToTenant(memberId, injectTenantId);
          tenantHelper.attachUserToTenant(outsiderId, otherTenantId);
          return new SeededPlayers(inject.get().getId(), memberId, outsiderId);
        });
  }

  private static User uniqueUser(String firstName) {
    return UserFixture.getUser(
        firstName, "Player", firstName.toLowerCase() + "-" + UUID.randomUUID() + "@test.invalid");
  }

  private String addInactiveAgent(String endpointId, String tenantId) {
    Agent agent = AgentFixture.createInactiveAgent();
    agent.setTenant(new Tenant(tenantId));
    agent.setAsset(entityManager.getReference(Asset.class, endpointId));
    // persist, not save: a merge would read the endpoint, which this tenant cannot see
    entityManager.persist(agent);
    return agent.getId();
  }

  private static List<String> agentIdsOf(ExecutableInject executableInject) {
    return executableInject.getAssets().stream()
        .map(asset -> (Endpoint) Hibernate.unproxy(asset))
        .flatMap(endpoint -> endpoint.getAgents().stream())
        .map(Agent::getId)
        .toList();
  }

  private <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }
}

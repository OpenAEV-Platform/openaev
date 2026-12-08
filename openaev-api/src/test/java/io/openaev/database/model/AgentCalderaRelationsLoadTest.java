package io.openaev.database.model;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The agents the Caldera executor spawns for an inject point to that inject and to their parent
 * agent. Fetched eagerly, they pulled the whole inject graph into every endpoint load: one SQL
 * statement of 57 joins, which PostgreSQL needed about 80 MB to plan on each execution.
 */
@Transactional
@DisplayName("Loading an endpoint does not load the inject of its Caldera agents")
class AgentCalderaRelationsLoadTest extends IntegrationTest {

  @Autowired private EntityManager entityManager;
  @Autowired private ObjectMapper mapper;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private InjectComposer injectComposer;

  @BeforeEach
  void setUp() {
    endpointComposer.reset();
    agentComposer.reset();
    injectComposer.reset();
  }

  @Test
  @DisplayName(
      "given an endpoint with a Caldera agent spawned for an inject, when the endpoint is loaded"
          + " then neither the inject nor the parent agent is loaded, and the agent still"
          + " serializes their ids")
  void given_calderaAgentSpawnedForInject_should_notLoadInjectNorParent_when_endpointLoaded()
      throws Exception {
    // Arrange: a Caldera agent spawned for an inject from a parent agent on another endpoint, so
    // the endpoint load does not bring the parent into the session through its own agents
    Inject inject = injectComposer.forInject(InjectFixture.getDefaultInject()).persist().get();
    Agent parent = AgentFixture.createDefaultAgentService();
    endpointComposer
        .forEndpoint(EndpointFixture.createEndpoint())
        .withAgent(agentComposer.forAgent(parent))
        .persist();
    Agent spawned = AgentFixture.createDefaultAgentSession();
    spawned.setParent(parent);
    spawned.setInject(inject);
    EndpointComposer.Composer endpoint =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint())
            .withAgent(agentComposer.forAgent(spawned))
            .persist();
    entityManager.flush();
    entityManager.clear();
    Statistics stats =
        entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
    // The statistics belong to the session factory shared by every test: put them back as found
    boolean statisticsWereEnabled = stats.isStatisticsEnabled();
    stats.setStatisticsEnabled(true);
    try {
      stats.clear();

      // Act
      Agent reloadedAgent =
          entityManager.find(Endpoint.class, endpoint.get().getId()).getAgents().getFirst();
      // Detached, as in a job running outside a transaction: a load would throw
      // LazyInitializationException
      entityManager.clear();
      String json = mapper.writeValueAsString(reloadedAgent);

      // Assert
      assertThat(stats.getEntityStatistics(Inject.class.getName()).getLoadCount())
          .as("the inject of a Caldera agent must not be loaded with its endpoint")
          .isZero();
      assertThat(stats.getEntityStatistics(Agent.class.getName()).getLoadCount())
          .as("the parent of a Caldera agent must not be loaded with its endpoint")
          .isEqualTo(1);
      assertThatJson(json)
          .isObject()
          .containsEntry("agent_inject", inject.getId())
          .containsEntry("agent_parent", parent.getId());
    } finally {
      stats.setStatisticsEnabled(statisticsWereEnabled);
    }
  }
}

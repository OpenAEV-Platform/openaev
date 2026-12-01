package io.openaev.rest.scenario;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.Objective;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.ObjectiveRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.ObjectiveFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The legacy launch copies the objectives and the lessons of a scenario to the new simulation.
 * Those rows have no tenant column: under the scope of every tenant of a caller of several tenants,
 * their events take the tenant of the scenario, so the stream delivers them to the consumers of
 * that tenant.
 *
 * <p>The call is sent on the non-prefixed route with no {@code X-Tenant-Ids} header, by a caller
 * who is a member of the default tenant and of the scenario's tenant.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@RecordApplicationEvents
@DisplayName("The legacy launch attributes its events to the tenant of the scenario")
class ScenarioLaunchEventTenantTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ObjectiveRepository objectiveRepository;
  @Autowired private LessonsCategoryRepository lessonsCategoryRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EntityManager manager;
  @Autowired private ApplicationEvents applicationEvents;

  @BeforeEach
  void before() {
    scenarioComposer.reset();
  }

  /** A scenario of a second tenant that carries an objective and a lessons category. */
  private record Seeded(Scenario scenario, String tenantId) {}

  private Seeded scenarioOfASecondTenantWithAnObjectiveAndALessonsCategory() throws Exception {
    String tenantB = tenantHelper.createTenantWithCurrentUser("launch-event-b").getId();
    assertThat(tenantB).isNotEqualTo(Tenant.DEFAULT_TENANT_UUID);
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(new Tenant(tenantB));
    ScenarioComposer.Composer seeded = scenarioComposer.forScenario(scenario).persist();
    Objective objective = ObjectiveFixture.getDefaultObjective();
    objective.setScenario(seeded.get());
    objectiveRepository.save(objective);
    LessonsCategory category = LessonsCategoryFixture.createDefaultLessonsCategory();
    category.setScenario(seeded.get());
    lessonsCategoryRepository.save(category);
    manager.flush();
    manager.clear();
    return new Seeded(seeded.get(), tenantB);
  }

  @Nested
  @DisplayName("Launch of a scenario of a tenant that is not the default one")
  class Launch {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a scope of several tenants and no header, should attribute every event")
    void given_scopeOfSeveralTenantsAndNoHeader_should_attributeEveryEventToTheScenarioTenant()
        throws Exception {
      // Arrange
      Seeded seeded = scenarioOfASecondTenantWithAnObjectiveAndALessonsCategory();
      TenantContext.clearCurrentTenant();
      applicationEvents.clear();

      // Act
      mvc.perform(
              post(SCENARIO_URI + "/" + seeded.scenario().getId() + "/exercise/running")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      List<BaseEvent> events = applicationEvents.stream(BaseEvent.class).toList();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof Objective);
      assertThat(events).anyMatch(event -> event.getInstance() instanceof LessonsCategory);
      assertThat(events)
          .allSatisfy(
              event -> {
                assertThat(event.getTenantId()).isEqualTo(seeded.tenantId());
                assertThat(event.isTenantAttributed()).isTrue();
              });
    }
  }
}

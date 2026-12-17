package io.openaev.rest.stream;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.Objective;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.ObjectiveRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.ObjectiveFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.VariableFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.VariableComposer;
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
 * The deletion of a simulation, a scenario or an atomic testing removes rows that have no tenant
 * column (objectives, lessons, variables, expectations). Under the scope of every tenant of a
 * caller of several tenants, no tenant is pinned, so their delete events take the tenant of the
 * deleted root, and the stream delivers them to the consumers of that tenant.
 *
 * <p>Each call is sent on the non-prefixed route with no {@code X-Tenant-Ids} header, by a caller
 * who is a member of the default tenant and of the tenant of the root.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@RecordApplicationEvents
@DisplayName("The deletion of a root attributes its events to the tenant of the root")
class DeletionEventTenantTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private VariableComposer variableComposer;
  @Autowired private ObjectiveRepository objectiveRepository;
  @Autowired private LessonsCategoryRepository lessonsCategoryRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EntityManager manager;
  @Autowired private ApplicationEvents applicationEvents;

  @BeforeEach
  void before() {
    exerciseComposer.reset();
    scenarioComposer.reset();
    injectComposer.reset();
    variableComposer.reset();
    injectExpectationComposer.reset();
  }

  private String secondTenant() throws Exception {
    String tenantId = tenantHelper.createTenantWithCurrentUser("deletion-event-b").getId();
    assertThat(tenantId).isNotEqualTo(Tenant.DEFAULT_TENANT_UUID);
    return tenantId;
  }

  private InjectComposer.Composer injectWithAnExpectation() {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withExpectation(
            injectExpectationComposer.forExpectation(
                InjectExpectationFixture.createDefaultDetectionInjectExpectation()));
  }

  /** The id of the inject of the simulation, which carries an expectation. */
  private record SeededSimulation(String simulationId, String injectId) {}

  private SeededSimulation simulationWithAnInjectAndAnExpectation(String tenantId) {
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    simulation.setTenant(new Tenant(tenantId));
    InjectComposer.Composer inject = injectWithAnExpectation();
    Exercise saved = exerciseComposer.forExercise(simulation).withInject(inject).persist().get();
    SeededSimulation seeded = new SeededSimulation(saved.getId(), inject.get().getId());
    manager.flush();
    manager.clear();
    return seeded;
  }

  private record SeededScenario(String scenarioId, String injectId) {}

  private SeededScenario scenarioWithChildren(String tenantId) {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(new Tenant(tenantId));
    InjectComposer.Composer inject = injectWithAnExpectation();
    Scenario saved =
        scenarioComposer
            .forScenario(scenario)
            .withVariable(variableComposer.forVariable(VariableFixture.getVariable()))
            .withInject(inject)
            .persist()
            .get();
    Objective objective = ObjectiveFixture.getDefaultObjective();
    objective.setScenario(saved);
    objectiveRepository.save(objective);
    LessonsCategory category = LessonsCategoryFixture.createDefaultLessonsCategory();
    category.setScenario(saved);
    lessonsCategoryRepository.save(category);
    manager.flush();
    manager.clear();
    return new SeededScenario(saved.getId(), inject.get().getId());
  }

  private List<BaseEvent> deleteEvents() {
    manager.flush();
    return applicationEvents.stream(BaseEvent.class)
        .filter(event -> ModelBaseListener.DATA_DELETE.equals(event.getType()))
        .toList();
  }

  private void assertEveryEventIsAttributedTo(List<BaseEvent> events, String tenantId) {
    assertThat(events)
        .allSatisfy(
            event -> {
              assertThat(event.getTenantId()).isEqualTo(tenantId);
              assertThat(event.isTenantAttributed()).isTrue();
            });
  }

  @Nested
  @DisplayName("Deletion of a root of a tenant that is not the default one")
  class Deletion {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a scenario, should attribute every delete event")
    void given_scenario_should_attributeEveryDeleteEventToTheScenarioTenant() throws Exception {
      // Arrange
      String tenantId = secondTenant();
      SeededScenario scenario = scenarioWithChildren(tenantId);
      applicationEvents.clear();

      // Act
      mvc.perform(delete(SCENARIO_URI + "/" + scenario.scenarioId()).with(csrf()))
          .andExpect(status().isOk());

      // Assert
      List<BaseEvent> events = deleteEvents();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof Objective);
      assertThat(events).anyMatch(event -> event.getInstance() instanceof LessonsCategory);
      assertThat(events).anyMatch(event -> event.getInstance() instanceof BaseInjectExpectation);
      assertEveryEventIsAttributedTo(events, tenantId);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given an atomic testing, should attribute every delete event")
    void given_atomicTesting_should_attributeEveryDeleteEventToTheInjectTenant() throws Exception {
      // Arrange
      String tenantId = secondTenant();
      String injectId =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withTenant(new Tenant(tenantId))
              .withExpectation(
                  injectExpectationComposer.forExpectation(
                      InjectExpectationFixture.createDefaultDetectionInjectExpectation()))
              .persist()
              .get()
              .getId();
      manager.flush();
      manager.clear();
      applicationEvents.clear();

      // Act
      mvc.perform(delete(ATOMIC_TESTING_URI + "/" + injectId).with(csrf()))
          .andExpect(status().isOk());

      // Assert
      List<BaseEvent> events = deleteEvents();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof BaseInjectExpectation);
      assertEveryEventIsAttributedTo(events, tenantId);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given an inject of a scenario, should attribute every delete event")
    void given_injectOfScenario_should_attributeEveryDeleteEventToTheScenarioTenant()
        throws Exception {
      // Arrange
      String tenantId = secondTenant();
      SeededScenario scenario = scenarioWithChildren(tenantId);
      applicationEvents.clear();

      // Act
      mvc.perform(
              delete(SCENARIO_URI + "/" + scenario.scenarioId() + "/injects/" + scenario.injectId())
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      List<BaseEvent> events = deleteEvents();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof BaseInjectExpectation);
      assertEveryEventIsAttributedTo(events, tenantId);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given an inject of a simulation, should attribute every delete event")
    void given_injectOfSimulation_should_attributeEveryDeleteEventToTheSimulationTenant()
        throws Exception {
      // Arrange
      String tenantId = secondTenant();
      SeededSimulation simulation = simulationWithAnInjectAndAnExpectation(tenantId);
      applicationEvents.clear();

      // Act
      mvc.perform(
              delete(
                      EXERCISE_URI
                          + "/"
                          + simulation.simulationId()
                          + "/injects/"
                          + simulation.injectId())
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      List<BaseEvent> events = deleteEvents();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof BaseInjectExpectation);
      assertEveryEventIsAttributedTo(events, tenantId);
    }
  }
}

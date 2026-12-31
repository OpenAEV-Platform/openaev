package io.openaev.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.engine.model.asset.AssetHandler;
import io.openaev.engine.model.asset.EsAsset;
import io.openaev.engine.model.finding.EsFinding;
import io.openaev.engine.model.finding.FindingHandler;
import io.openaev.engine.model.inject.EsInject;
import io.openaev.engine.model.inject.InjectHandler;
import io.openaev.engine.model.injectexpectation.EsInjectExpectation;
import io.openaev.engine.model.injectexpectation.InjectExpectationHandler;
import io.openaev.engine.model.scenario.EsScenario;
import io.openaev.engine.model.scenario.ScenarioHandler;
import io.openaev.engine.model.simulation.EsSimulation;
import io.openaev.engine.model.simulation.SimulationHandler;
import io.openaev.engine.model.vulnerableendpoint.EsVulnerableEndpoint;
import io.openaev.engine.model.vulnerableendpoint.VulnerableEndpointHandler;
import io.openaev.utils.SensitiveValueMaskingUtils;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.annotation.Transactional;

/**
 * Non-regression tests for the four {@code findForIndexing} queries (Endpoint, Exercise, Scenario,
 * InjectExpectation).
 *
 * <p>Each test verifies that an entity whose only change is on a <em>linked</em> row (e.g. an
 * inject updated after {@code :from}) still appears in the indexing results. This catches silent
 * failures in the changed-set CTE logic that would otherwise only surface weeks later in
 * production.
 *
 * @see io.openaev.engine.InjectHandlerTest
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DisplayName("findForIndexing non-regression tests")
class IndexingRegressionTest extends IntegrationTest {

  @Autowired private InjectHandler injectHandler;
  @Autowired private AssetHandler assetHandler;
  @Autowired private SimulationHandler simulationHandler;
  @Autowired private ScenarioHandler scenarioHandler;
  @Autowired private InjectExpectationHandler injectExpectationHandler;
  @Autowired private VulnerableEndpointHandler vulnerableEndpointHandler;
  @Autowired private FindingHandler findingHandler;

  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private CollectorComposer collectorComposer;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;
  @Autowired private FindingComposer findingComposer;
  @Autowired private FindingLocationComposer findingLocationComposer;
  @Autowired private FindingOccurrenceComposer findingOccurrenceComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private UserComposer userComposer;

  /** A point in time used as the {@code :from} parameter — 1 hour ago. */
  private static final Instant FROM = Instant.now().minus(1, ChronoUnit.HOURS);

  /** A point in time safely before {@code FROM}. */
  private static final Instant PAST = FROM.minus(1, ChronoUnit.DAYS);

  @BeforeEach
  void setUp() {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    endpointComposer.reset();
    assetGroupComposer.reset();
    injectExpectationComposer.reset();
    agentComposer.reset();
    collectorComposer.reset();
    securityPlatformComposer.reset();
    findingComposer.reset();
    findingOccurrenceComposer.reset();
    teamComposer.reset();
    userComposer.reset();
  }

  // ---------------------------------------------------------------------------
  // Helpers — push a row's updated_at into the past via native SQL so that the
  // only "recent" change comes from a linked row.
  // ---------------------------------------------------------------------------

  private void pushScenarioToPast(String scenarioId) {
    entityManager
        .createNativeQuery("UPDATE scenarios SET scenario_updated_at = :ts WHERE scenario_id = :id")
        .setParameter("ts", PAST)
        .setParameter("id", scenarioId)
        .executeUpdate();
  }

  private void pushExerciseToPast(String exerciseId) {
    entityManager
        .createNativeQuery("UPDATE exercises SET exercise_updated_at = :ts WHERE exercise_id = :id")
        .setParameter("ts", PAST)
        .setParameter("id", exerciseId)
        .executeUpdate();
  }

  private void pushEndpointToPast(String assetId) {
    entityManager
        .createNativeQuery("UPDATE assets SET asset_updated_at = :ts WHERE asset_id = :id")
        .setParameter("ts", PAST)
        .setParameter("id", assetId)
        .executeUpdate();
  }

  private void pushInjectToPast(String injectId) {
    entityManager
        .createNativeQuery("UPDATE injects SET inject_updated_at = :ts WHERE inject_id = :id")
        .setParameter("ts", PAST)
        .setParameter("id", injectId)
        .executeUpdate();
  }

  private void pushExpectationToPast(String expectationId) {
    entityManager
        .createNativeQuery(
            "UPDATE injects_expectations SET inject_expectation_updated_at = :ts"
                + " WHERE inject_expectation_id = :id")
        .setParameter("ts", PAST)
        .setParameter("id", expectationId)
        .executeUpdate();
  }

  private void touchInject(String injectId) {
    entityManager
        .createNativeQuery("UPDATE injects SET inject_updated_at = :ts WHERE inject_id = :id")
        .setParameter("ts", Instant.now())
        .setParameter("id", injectId)
        .executeUpdate();
  }

  // ---------------------------------------------------------------------------
  // Inject
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("InjectHandler.findForIndexing")
  class InjectIndexing {

    @Test
    @DisplayName("Inject appears when its own updated_at is after :from")
    void inject_reindexed_when_updated() {
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();

      Inject inject = injectWrapper.get();
      pushInjectToPast(inject.getId());
      touchInject(inject.getId());
      entityManager.flush();
      entityManager.clear();

      List<EsInject> results = injectHandler.fetch(FROM, 5000);

      assertThat(results).anyMatch(es -> es.getBase_id().equals(inject.getId()));
    }

    @Test
    @DisplayName("Inject correlated subqueries return correct data")
    void inject_correlated_subqueries_return_correct_data() {
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      Inject inject = injectWrapper.get();
      List<EsInject> results = injectHandler.fetch(null, 5000);

      EsInject esInject =
          results.stream()
              .filter(es -> es.getBase_id().equals(inject.getId()))
              .findFirst()
              .orElseThrow(() -> new AssertionError("Inject not found in indexing results"));

      assertThat(esInject.getInject_title()).isEqualTo(inject.getTitle());
      assertThat(esInject.getBase_id()).isNotNull();
    }

    @Test
    @DisplayName("Inject batch size limit is respected by ranked CTE")
    void inject_batch_limit_is_respected() {
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
          .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
          .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
          .persist();
      entityManager.flush();
      entityManager.clear();

      List<EsInject> results = injectHandler.fetch(null, 2);

      assertThat(results).hasSize(2);
    }

    @Test
    @DisplayName("Multi-batch cursor loop indexes all injects without skips or duplicates")
    void multi_batch_cursor_no_skips_or_duplicates() {
      // Arrange — create 7 injects with distinct timestamps so ordering is deterministic
      int totalInjects = 7;
      int batchSize = 3;
      ScenarioComposer.Composer scenarioWrapper =
          scenarioComposer.forScenario(ScenarioFixture.createDefaultIncidentResponseScenario());
      Set<String> expectedIds = new HashSet<>();
      for (int i = 0; i < totalInjects; i++) {
        InjectComposer.Composer inj = injectComposer.forInject(InjectFixture.getDefaultInject());
        scenarioWrapper.withInject(inj);
      }
      scenarioWrapper.persist();
      entityManager.flush();

      // Assign distinct updated_at timestamps so each batch has a clear ordering
      List<?> injectIds =
          entityManager
              .createNativeQuery(
                  "SELECT inject_id FROM injects WHERE inject_scenario = :sid ORDER BY inject_id")
              .setParameter("sid", scenarioWrapper.get().getId())
              .getResultList();
      Instant base = FROM.plusSeconds(1);
      for (int i = 0; i < injectIds.size(); i++) {
        entityManager
            .createNativeQuery("UPDATE injects SET inject_updated_at = :ts WHERE inject_id = :id")
            .setParameter("ts", base.plusSeconds(i))
            .setParameter("id", injectIds.get(i).toString())
            .executeUpdate();
        expectedIds.add(injectIds.get(i).toString());
      }
      entityManager.flush();
      entityManager.clear();

      // Act — simulate the indexing cursor loop
      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      int maxIterations = (totalInjects / batchSize) + 2; // safety bound

      while (iterations < maxIterations) {
        List<EsInject> batch = injectHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsInject es : batch) {
          assertThat(collectedIds.add(es.getBase_id()))
              .as("Duplicate detected: %s at iteration %d", es.getBase_id(), iterations)
              .isTrue();
        }
        cursor = batch.getLast().getBase_updated_at();
        iterations++;
      }

      // Assert — every inject was indexed exactly once
      assertThat(collectedIds).containsExactlyInAnyOrderElementsOf(expectedIds);
    }

    @Test
    @DisplayName(
        "Cursor advances when dependency triggers parent inclusion (stuck cursor regression)")
    void cursor_advances_when_dependency_triggers_parent() {
      // If a dependency row is updated, the parent inject is included in changed_injects.
      // Without the WHERE GREATEST(...) > :from fix, parent's own GREATEST could be <= cursor.
      // This test ensures the cursor always advances even in this scenario.

      int total = 4;
      int batchSize = 2;
      ScenarioComposer.Composer scenarioWrapper =
          scenarioComposer.forScenario(ScenarioFixture.createDefaultIncidentResponseScenario());
      Set<String> injectIds = new HashSet<>();
      for (int i = 0; i < total; i++) {
        InjectComposer.Composer inj = injectComposer.forInject(InjectFixture.getDefaultInject());
        scenarioWrapper.withInject(inj);
      }
      scenarioWrapper.persist();
      entityManager.flush();

      // Assign distinct timestamps AFTER :from so they are indexable and cursor advances
      List<?> ids =
          entityManager
              .createNativeQuery(
                  "SELECT inject_id FROM injects WHERE inject_scenario = :sid ORDER BY inject_id")
              .setParameter("sid", scenarioWrapper.get().getId())
              .getResultList();
      Instant base = FROM.plusSeconds(1);
      for (int i = 0; i < ids.size(); i++) {
        String id = ids.get(i).toString();
        entityManager
            .createNativeQuery("UPDATE injects SET inject_updated_at = :ts WHERE inject_id = :id")
            .setParameter("ts", base.plusSeconds(i))
            .setParameter("id", id)
            .executeUpdate();
        injectIds.add(id);
      }
      entityManager.flush();
      entityManager.clear();

      // Simulate cursor loop and verify advancement
      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      while (iterations < total + 3) {
        List<EsInject> batch = injectHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsInject es : batch) {
          collectedIds.add(es.getBase_id());
        }
        Instant newCursor = batch.getLast().getBase_updated_at();
        assertThat(newCursor).as("Cursor must advance (iteration %d)", iterations).isAfter(cursor);
        cursor = newCursor;
        iterations++;
      }

      assertThat(collectedIds).containsAll(injectIds);
    }
  }

  // ---------------------------------------------------------------------------
  // Scenario
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("ScenarioHandler.findForIndexing")
  class ScenarioIndexing {

    @Test
    @DisplayName("Scenario appears when only its linked inject was updated after :from")
    void scenario_reindexed_when_linked_inject_updated() {
      // Arrange — create a scenario with an inject
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
              .withInject(injectWrapper)
              .persist()
              .get();
      entityManager.flush();

      // Push the scenario's own updated_at into the past
      pushScenarioToPast(scenario.getId());
      // The inject's updated_at stays at now() — recent
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsScenario> results = scenarioHandler.fetch(FROM, 5000);

      // Assert — scenario must appear because its inject is recent
      assertThat(results).anyMatch(es -> es.getBase_id().equals(scenario.getId()));
    }

    @Test
    @DisplayName("Multi-batch cursor loop indexes all scenarios without skips or duplicates")
    void multi_batch_cursor_no_skips_or_duplicates() {
      int total = 5;
      int batchSize = 2;
      Set<String> expectedIds = new HashSet<>();

      for (int i = 0; i < total; i++) {
        Scenario s =
            scenarioComposer
                .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
                .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
                .persist()
                .get();
        expectedIds.add(s.getId());
      }
      entityManager.flush();

      // Assign distinct timestamps on scenarios AND their injects so GREATEST is deterministic
      int i = 0;
      for (String id : expectedIds) {
        Instant ts = FROM.plusSeconds(++i);
        entityManager
            .createNativeQuery(
                "UPDATE scenarios SET scenario_updated_at = :ts WHERE scenario_id = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
        entityManager
            .createNativeQuery(
                "UPDATE injects SET inject_updated_at = :ts WHERE inject_scenario = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
      }
      entityManager.flush();
      entityManager.clear();

      // Simulate cursor loop
      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      while (iterations < total + 2) {
        List<EsScenario> batch = scenarioHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsScenario es : batch) {
          assertThat(collectedIds.add(es.getBase_id()))
              .as("Duplicate: %s", es.getBase_id())
              .isTrue();
        }
        cursor = batch.getLast().getBase_updated_at();
        iterations++;
      }

      assertThat(collectedIds).containsExactlyInAnyOrderElementsOf(expectedIds);
    }
  }

  // ---------------------------------------------------------------------------
  // Exercise (Simulation)
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("SimulationHandler.findForIndexing")
  class SimulationIndexing {

    @Test
    @DisplayName("Exercise appears when only its linked inject was updated after :from")
    void exercise_reindexed_when_linked_inject_updated() {
      // Arrange — create an exercise with an inject
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      Exercise exercise =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(injectWrapper)
              .persist()
              .get();
      entityManager.flush();

      // Push the exercise's own updated_at into the past
      pushExerciseToPast(exercise.getId());
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsSimulation> results = simulationHandler.fetch(FROM, 5000);

      // Assert — exercise must appear because its inject is recent
      assertThat(results).anyMatch(es -> es.getBase_id().equals(exercise.getId()));
    }

    @Test
    @DisplayName("Multi-batch cursor loop indexes all exercises without skips or duplicates")
    void multi_batch_cursor_no_skips_or_duplicates() {
      int total = 5;
      int batchSize = 2;
      Set<String> expectedIds = new HashSet<>();

      for (int i = 0; i < total; i++) {
        Exercise ex =
            exerciseComposer
                .forExercise(ExerciseFixture.createDefaultExercise())
                .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
                .persist()
                .get();
        expectedIds.add(ex.getId());
      }
      entityManager.flush();

      // Set distinct timestamps on exercises AND their injects so GREATEST is deterministic
      int i = 0;
      for (String id : expectedIds) {
        Instant ts = FROM.plusSeconds(++i);
        entityManager
            .createNativeQuery(
                "UPDATE exercises SET exercise_updated_at = :ts WHERE exercise_id = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
        entityManager
            .createNativeQuery(
                "UPDATE injects SET inject_updated_at = :ts WHERE inject_exercise = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
      }
      entityManager.flush();
      entityManager.clear();

      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      while (iterations < total + 2) {
        List<EsSimulation> batch = simulationHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsSimulation es : batch) {
          assertThat(collectedIds.add(es.getBase_id()))
              .as("Duplicate: %s", es.getBase_id())
              .isTrue();
        }
        cursor = batch.getLast().getBase_updated_at();
        iterations++;
      }

      assertThat(collectedIds).containsExactlyInAnyOrderElementsOf(expectedIds);
    }
  }

  // ---------------------------------------------------------------------------
  // Endpoint
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("AssetHandler.findForIndexing")
  class EndpointIndexing {

    @Test
    @DisplayName("Endpoint appears when only its linked inject was updated after :from")
    void endpoint_reindexed_when_linked_inject_updated() {
      // Arrange — create an endpoint linked to an inject via a scenario
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withEndpoint(endpointWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();

      Endpoint endpoint = endpointWrapper.get();
      Inject inject = injectWrapper.get();

      // Push the endpoint's own updated_at into the past
      pushEndpointToPast(endpoint.getId());
      // Also push the inject so the only "recent" change must come from touching it
      pushInjectToPast(inject.getId());
      // Now touch the inject so it becomes recent again
      touchInject(inject.getId());
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsAsset> results = assetHandler.fetch(FROM, 5000);

      // Assert — endpoint must appear because its linked inject is recent
      assertThat(results).anyMatch(es -> es.getBase_id().equals(endpoint.getId()));
    }

    @Test
    @DisplayName("Multi-batch cursor loop indexes all endpoints without skips or duplicates")
    void multi_batch_cursor_no_skips_or_duplicates() {
      int total = 5;
      int batchSize = 2;
      Set<String> expectedIds = new HashSet<>();

      for (int i = 0; i < total; i++) {
        EndpointComposer.Composer ep =
            endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
        InjectComposer.Composer inj =
            injectComposer.forInject(InjectFixture.getDefaultInject()).withEndpoint(ep);
        scenarioComposer
            .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
            .withInject(inj)
            .persist();
        expectedIds.add(ep.get().getId());
      }
      entityManager.flush();

      // Set distinct timestamps on endpoints AND their injects so GREATEST is deterministic
      int i = 0;
      for (String id : expectedIds) {
        Instant ts = FROM.plusSeconds(++i);
        entityManager
            .createNativeQuery("UPDATE assets SET asset_updated_at = :ts WHERE asset_id = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
        entityManager
            .createNativeQuery(
                "UPDATE injects SET inject_updated_at = :ts WHERE inject_id IN"
                    + " (SELECT inject_id FROM injects_assets WHERE asset_id = :id)")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
      }
      entityManager.flush();
      entityManager.clear();

      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      while (iterations < total + 2) {
        List<EsAsset> batch = assetHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsAsset es : batch) {
          assertThat(collectedIds.add(es.getBase_id()))
              .as("Duplicate: %s", es.getBase_id())
              .isTrue();
        }
        cursor = batch.getLast().getBase_updated_at();
        iterations++;
      }

      assertThat(collectedIds).containsExactlyInAnyOrderElementsOf(expectedIds);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"asset", "inject", "exercise", "scenario", "finding"})
    @DisplayName("Endpoint cursor is the date of the only row that changed after :from")
    void given_oneChangedSource_should_returnItsDateAsCursor(String source) {
      // Arrange
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      FindingComposer.Composer findingWrapper =
          findingComposer
              .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
              .withEndpoint(endpointWrapper);
      InjectComposer.Composer scenarioInject =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withEndpoint(endpointWrapper)
              .withFinding(findingWrapper);
      InjectComposer.Composer simulationInject =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withEndpoint(endpointWrapper);
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
              .withInject(scenarioInject)
              .persist()
              .get();
      Exercise exercise =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(simulationInject)
              .persist()
              .get();
      entityManager.flush();

      String endpointId = endpointWrapper.get().getId();
      Map<String, String> ids =
          Map.of(
              "asset", endpointId,
              "inject", simulationInject.get().getId(),
              "exercise", exercise.getId(),
              "scenario", scenario.getId(),
              "finding", findingWrapper.get().getId());
      ids.forEach((table, id) -> setUpdatedAt(table, id, PAST));
      setUpdatedAt("inject", scenarioInject.get().getId(), PAST);
      Instant changedAt = FROM.plusSeconds(10).truncatedTo(ChronoUnit.MILLIS);
      setUpdatedAt(source, ids.get(source), changedAt);
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsAsset> results = assetHandler.fetch(FROM, 5000);

      // Assert
      assertThat(results)
          .filteredOn(es -> es.getBase_id().equals(endpointId))
          .singleElement()
          .extracting(EsAsset::getBase_updated_at)
          .isEqualTo(changedAt);
    }

    private void setUpdatedAt(String entity, String id, Instant ts) {
      entityManager
          .createNativeQuery(
              "UPDATE %ss SET %s_updated_at = :ts WHERE %s_id = :id"
                  .formatted(entity, entity, entity))
          .setParameter("ts", ts)
          .setParameter("id", id)
          .executeUpdate();
    }
  }

  // ---------------------------------------------------------------------------
  // InjectExpectation
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("InjectExpectationHandler.findForIndexing")
  class InjectExpectationIndexing {

    @Test
    @DisplayName("Expectation appears when only its linked inject was updated after :from")
    void expectation_reindexed_when_linked_inject_updated() {
      // Arrange — create an inject with an expectation inside a scenario
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      BaseInjectExpectation expectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      InjectExpectationComposer.Composer expectationWrapper =
          injectExpectationComposer.forExpectation(expectation).withEndpoint(endpointWrapper);
      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withExpectation(expectationWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();

      Inject inject = injectWrapper.get();

      // Push the expectation's own updated_at into the past
      pushExpectationToPast(expectation.getId());
      // Also push the inject then touch it so the inject is the only recent change
      pushInjectToPast(inject.getId());
      touchInject(inject.getId());
      entityManager.flush();
      entityManager.clear();

      // Act — the handler filters out agent-level expectations, so we pass null/large limit
      List<EsInjectExpectation> results = injectExpectationHandler.fetch(FROM, 5000);

      // Assert — expectation must appear because its linked inject is recent
      assertThat(results).anyMatch(es -> es.getBase_id().equals(expectation.getId()));
    }

    @Test
    @DisplayName(
        "Agentless expectation keeps security platforms side from agent-level expectation results")
    void
        given_agentless_expectation_should_index_security_platforms_from_agent_expectation_results() {
      // Arrange
      SecurityPlatformComposer.Composer securityPlatform =
          securityPlatformComposer
              .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR test", "EDR"))
              .persist();
      Collector collector =
          collectorComposer
              .forCollector(CollectorFixture.createDefaultCollector("collector-edr"))
              .withSecurityPlatform(securityPlatform)
              .persist()
              .get();

      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      endpointWrapper.persist();

      BaseInjectExpectation agentlessExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      InjectExpectationComposer.Composer agentlessExpectationWrapper =
          injectExpectationComposer
              .forExpectation(agentlessExpectation)
              .withEndpoint(endpointWrapper);

      Agent agent = AgentFixture.createDefaultAgentService();
      agent.setAsset(endpointWrapper.get());
      entityManager.persist(agent);
      entityManager.flush();
      Agent persistedAgent = entityManager.getReference(Agent.class, agent.getId());

      DetectionInjectExpectation agentExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      agentExpectation.setAgent(persistedAgent);
      agentExpectation.setResults(
          List.of(
              InjectExpectationResult.builder()
                  .sourceId(collector.getId())
                  .sourceType("collector")
                  .sourceName(collector.getName())
                  .result("detected")
                  .score(100.0)
                  .date(Instant.now())
                  .build()));
      InjectExpectationComposer.Composer agentExpectationWrapper =
          injectExpectationComposer.forExpectation(agentExpectation).withEndpoint(endpointWrapper);

      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withExpectation(agentlessExpectationWrapper)
              .withExpectation(agentExpectationWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsInjectExpectation> results = injectExpectationHandler.fetch(FROM, 5000);

      // Assert
      assertThat(results)
          .filteredOn(es -> es.getBase_id().equals(agentlessExpectation.getId()))
          .singleElement()
          .satisfies(
              es ->
                  assertThat(es.getBase_security_platforms_side())
                      .contains(securityPlatform.get().getId()));
    }

    @Test
    @DisplayName("Each security platform gets the verdict of its own results")
    void given_onePlatformSucceedingAndOneFailing_should_indexEachVerdict() {
      // Arrange
      Collector detecting = persistCollectorWithPlatform("collector-detecting");
      Collector missing = persistCollectorWithPlatform("collector-missing");
      Collector silent = persistCollectorWithPlatform("collector-silent");
      BaseInjectExpectation assetExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      persistInjectWith(
          injectExpectationComposer
              .forExpectation(assetExpectation)
              .withEndpoint(persistEndpoint())
              .withResult(collectorResult(detecting, 100.0))
              .withResult(collectorResult(missing, 0.0))
              .withResult(collectorResult(silent, null)));

      // Act
      EsInjectExpectation indexed = fetchIndexed(assetExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_side())
          .containsExactlyInAnyOrder(
              platformOf(detecting), platformOf(missing), platformOf(silent));
      assertThat(indexed.getBase_security_platforms_succeeded_side())
          .containsExactly(platformOf(detecting));
      assertThat(indexed.getBase_security_platforms_failed_side())
          .containsExactly(platformOf(missing));
    }

    @ParameterizedTest(name = "at least one: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("The verdict of a platform on an asset follows the rule of the expectation")
    void given_oneAgentOfTwoSucceeding_should_rollUpPlatformVerdictWithTheExpectationRule(
        boolean expectationGroup) {
      // Arrange
      Collector collector = persistCollectorWithPlatform("collector-two-agents");
      Agent first = AgentFixture.createDefaultAgentService();
      first.setExecutedByUser("first");
      Agent second = AgentFixture.createDefaultAgentService();
      second.setExecutedByUser("second");
      AgentComposer.Composer firstAgent = agentComposer.forAgent(first);
      AgentComposer.Composer secondAgent = agentComposer.forAgent(second);
      EndpointComposer.Composer endpoint =
          endpointComposer
              .forEndpoint(EndpointFixture.createEndpoint())
              .withAgent(firstAgent)
              .withAgent(secondAgent)
              .persist();
      DetectionInjectExpectation assetExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      assetExpectation.setExpectationGroup(expectationGroup);
      persistInjectWith(
          injectExpectationComposer.forExpectation(assetExpectation).withEndpoint(endpoint),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withEndpoint(endpoint)
              .withAgent(firstAgent)
              .withResult(collectorResult(collector, 0.0)),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withEndpoint(endpoint)
              .withAgent(secondAgent)
              .withResult(collectorResult(collector, 100.0)));

      // Act
      EsInjectExpectation indexed = fetchIndexed(assetExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_succeeded_side().isEmpty())
          .isNotEqualTo(expectationGroup);
      assertThat(indexed.getBase_security_platforms_failed_side().isEmpty())
          .isEqualTo(expectationGroup);
    }

    @ParameterizedTest(name = "at least one asset: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("The verdict of a platform on an asset group follows the rule of the expectation")
    void given_assetGroup_should_rollUpPlatformVerdictWithTheExpectationRule(
        boolean expectationGroup) {
      // Arrange
      Collector collector = persistCollectorWithPlatform("collector-group");
      AssetGroupComposer.Composer assetGroup =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("platform verdicts"))
              .persist();
      DetectionInjectExpectation groupExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      groupExpectation.setExpectationGroup(expectationGroup);
      persistInjectWith(
          injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(assetGroup),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withAssetGroup(assetGroup)
              .withEndpoint(persistEndpoint())
              .withResult(collectorResult(collector, 100.0)),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withAssetGroup(assetGroup)
              .withEndpoint(persistEndpoint())
              .withResult(collectorResult(collector, 0.0)));

      // Act
      EsInjectExpectation indexed = fetchIndexed(groupExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_succeeded_side().isEmpty())
          .isNotEqualTo(expectationGroup);
      assertThat(indexed.getBase_security_platforms_failed_side().isEmpty())
          .isEqualTo(expectationGroup);
    }

    @Test
    @DisplayName("An untested asset is left out of the verdict of a platform")
    void given_untestedAsset_should_leaveItOutOfThePlatformVerdict() {
      // Arrange
      Collector collector = persistCollectorWithPlatform("collector-untested");
      AssetGroupComposer.Composer assetGroup =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("untested asset"))
              .persist();
      DetectionInjectExpectation groupExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      groupExpectation.setExpectationGroup(false);
      InjectExpectationResult untested = collectorResult(collector, null);
      untested.setResult(BaseInjectExpectation.UNTESTED_NEVER_RAN);
      persistInjectWith(
          injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(assetGroup),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withAssetGroup(assetGroup)
              .withEndpoint(persistEndpoint())
              .withResult(collectorResult(collector, 100.0)),
          injectExpectationComposer
              .forExpectation(InjectExpectationFixture.createDefaultDetectionInjectExpectation())
              .withAssetGroup(assetGroup)
              .withEndpoint(persistEndpoint())
              .withResult(untested));

      // Act
      EsInjectExpectation indexed = fetchIndexed(groupExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_succeeded_side())
          .containsExactly(platformOf(collector));
      assertThat(indexed.getBase_security_platforms_failed_side()).isEmpty();
    }

    @Test
    @DisplayName("A platform with only untested results is not attached to the expectation")
    void given_onlyUntestedResults_should_notIndexThePlatform() {
      // Arrange
      Collector collector = persistCollectorWithPlatform("collector-only-untested");
      InjectExpectationResult untested = collectorResult(collector, null);
      untested.setResult(BaseInjectExpectation.UNTESTED_NEVER_RAN);
      BaseInjectExpectation assetExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      persistInjectWith(
          injectExpectationComposer
              .forExpectation(assetExpectation)
              .withEndpoint(persistEndpoint())
              .withResult(untested));

      // Act
      EsInjectExpectation indexed = fetchIndexed(assetExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_side()).isEmpty();
      assertThat(indexed.getBase_security_platforms_succeeded_side()).isEmpty();
      assertThat(indexed.getBase_security_platforms_failed_side()).isEmpty();
    }

    @Test
    @DisplayName("A result keeps its saved platform when its collector is linked to another one")
    void given_relinkedCollector_should_keepThePlatformSavedOnTheResult() {
      // Arrange
      Collector collector = persistCollectorWithPlatform("collector-relinked");
      String savedPlatformId =
          securityPlatformComposer
              .forSecurityPlatform(SecurityPlatformFixture.createDefault("previous EDR", "EDR"))
              .persist()
              .get()
              .getId();
      InjectExpectationResult result = collectorResult(collector, 100.0);
      result.setSourceAssetId(savedPlatformId);
      AssetGroupComposer.Composer assetGroup =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("relinked collector"))
              .persist();
      DetectionInjectExpectation groupExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      DetectionInjectExpectation assetExpectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      persistInjectWith(
          injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(assetGroup),
          injectExpectationComposer
              .forExpectation(assetExpectation)
              .withAssetGroup(assetGroup)
              .withEndpoint(persistEndpoint())
              .withResult(result));

      // Act
      EsInjectExpectation indexedAsset = fetchIndexed(assetExpectation);
      EsInjectExpectation indexedGroup = fetchIndexed(groupExpectation);

      // Assert
      assertThat(indexedAsset.getBase_security_platforms_side()).containsExactly(savedPlatformId);
      assertThat(indexedGroup.getBase_security_platforms_side()).containsExactly(savedPlatformId);
    }

    @Test
    @DisplayName("A confirmed vulnerability wins over a clean result of the same platform")
    void given_cleanAndVulnerableResultsOfOnePlatform_should_indexThePlatformAsFailed() {
      // Arrange
      Collector clean = persistCollectorWithPlatform("collector-clean");
      Collector finding = CollectorFixture.createDefaultCollector("collector-finding");
      finding.setSecurityPlatform(clean.getSecurityPlatform());
      collectorComposer.forCollector(finding).persist();
      BaseInjectExpectation vulnerabilityExpectation =
          InjectExpectationFixture.createVulnerabilityInjectExpectation(null, null);
      vulnerabilityExpectation.setName("Vulnerability");
      persistInjectWith(
          injectExpectationComposer
              .forExpectation(vulnerabilityExpectation)
              .withEndpoint(persistEndpoint())
              .withResult(collectorResult(clean, 100.0))
              .withResult(collectorResult(finding, 0.0)));

      // Act
      EsInjectExpectation indexed = fetchIndexed(vulnerabilityExpectation);

      // Assert
      assertThat(indexed.getBase_security_platforms_failed_side())
          .containsExactly(platformOf(clean));
      assertThat(indexed.getBase_security_platforms_succeeded_side()).isEmpty();
    }

    private Collector persistCollectorWithPlatform(String name) {
      return collectorComposer
          .forCollector(CollectorFixture.createDefaultCollector(name))
          .withSecurityPlatform(
              securityPlatformComposer.forSecurityPlatform(
                  SecurityPlatformFixture.createDefault(name, "EDR")))
          .persist()
          .get();
    }

    private String platformOf(Collector collector) {
      return collector.getSecurityPlatform().getId();
    }

    private EndpointComposer.Composer persistEndpoint() {
      return endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist();
    }

    private InjectExpectationResult collectorResult(Collector collector, Double score) {
      return InjectExpectationResult.builder()
          .sourceId(collector.getId())
          .sourceType("collector")
          .sourceName(collector.getName())
          .result("result")
          .score(score)
          .date(Instant.now())
          .build();
    }

    private void persistInjectWith(InjectExpectationComposer.Composer... expectations) {
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      Arrays.stream(expectations).forEach(injectWrapper::withExpectation);
      injectWrapper.persist();
      entityManager.flush();
      entityManager.clear();
    }

    private EsInjectExpectation fetchIndexed(BaseInjectExpectation expectation) {
      return injectExpectationHandler.fetch(FROM, 5000).stream()
          .filter(es -> es.getBase_id().equals(expectation.getId()))
          .findFirst()
          .orElseThrow();
    }

    @Test
    @DisplayName("Per-player expectations are excluded, the team-level row is indexed")
    void given_perPlayerExpectation_should_indexOnlyTeamLevelRow() {
      // Per-player rows (user_id NOT NULL) double-counted every manual expectation: the
      // team-level row already represents the players, so only it must be indexed.
      TeamComposer.Composer teamWrapper = teamComposer.forTeam(TeamFixture.getDefaultTeam());
      UserComposer.Composer userWrapper = userComposer.forUser(UserFixture.getUser());

      ManualInjectExpectation teamExpectation =
          InjectExpectationFixture.createManualInjectExpectation(null, null);
      InjectExpectationComposer.Composer teamExpectationWrapper =
          injectExpectationComposer.forExpectation(teamExpectation).withTeam(teamWrapper);

      ManualInjectExpectation playerExpectation =
          InjectExpectationFixture.createManualInjectExpectation(null, null);
      InjectExpectationComposer.Composer playerExpectationWrapper =
          injectExpectationComposer
              .forExpectation(playerExpectation)
              .withTeam(teamWrapper)
              .withUser(userWrapper);

      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withExpectation(teamExpectationWrapper)
              .withExpectation(playerExpectationWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      List<EsInjectExpectation> results = injectExpectationHandler.fetch(null, 5000);

      assertThat(results)
          .as("the team-level expectation must be indexed")
          .anyMatch(es -> es.getBase_id().equals(teamExpectation.getId()));
      assertThat(results)
          .as("the per-player expectation must NOT be indexed (double-counting)")
          .noneMatch(es -> es.getBase_id().equals(playerExpectation.getId()));
    }

    @Test
    @DisplayName(
        "Security platform attribution ignores agent-level children of a different expectation"
            + " type")
    void given_agentChildOfDifferentType_should_notAttributeItsPlatformsToParent() {
      // The agent_security_platforms CTE is scoped to the SAME expectation type as the parent:
      // a platform that DETECTED must not be blamed on (or credited to) a PREVENTION doc of the
      // same inject.
      SecurityPlatformComposer.Composer securityPlatform =
          securityPlatformComposer
              .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR scoping", "EDR"))
              .persist();
      Collector collector =
          collectorComposer
              .forCollector(CollectorFixture.createDefaultCollector("collector-edr-scoping"))
              .withSecurityPlatform(securityPlatform)
              .persist()
              .get();

      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      endpointWrapper.persist();

      BaseInjectExpectation agentlessDetection =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      InjectExpectationComposer.Composer agentlessDetectionWrapper =
          injectExpectationComposer
              .forExpectation(agentlessDetection)
              .withEndpoint(endpointWrapper);

      Agent agent = AgentFixture.createDefaultAgentService();
      agent.setAsset(endpointWrapper.get());
      entityManager.persist(agent);
      entityManager.flush();
      Agent persistedAgent = entityManager.getReference(Agent.class, agent.getId());

      // Agent-level child of a DIFFERENT type (prevention) carrying the collector result
      PreventionInjectExpectation agentPrevention =
          InjectExpectationFixture.createPreventionInjectExpectation(null, persistedAgent);
      agentPrevention.setAsset(endpointWrapper.get());
      agentPrevention.setResults(
          List.of(
              InjectExpectationResult.builder()
                  .sourceId(collector.getId())
                  .sourceType("collector")
                  .sourceName(collector.getName())
                  .result("prevented")
                  .score(100.0)
                  .date(Instant.now())
                  .build()));
      InjectExpectationComposer.Composer agentPreventionWrapper =
          injectExpectationComposer.forExpectation(agentPrevention).withEndpoint(endpointWrapper);

      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withExpectation(agentlessDetectionWrapper)
              .withExpectation(agentPreventionWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      List<EsInjectExpectation> results = injectExpectationHandler.fetch(FROM, 5000);

      assertThat(results)
          .filteredOn(es -> es.getBase_id().equals(agentlessDetection.getId()))
          .singleElement()
          .satisfies(
              es ->
                  assertThat(es.getBase_security_platforms_side())
                      .as("a prevention child's platform must not leak into the detection doc")
                      .doesNotContain(securityPlatform.get().getId()));
    }

    @Test
    @DisplayName("Agent-level expectations are excluded by the CTE filter")
    void agent_expectations_are_excluded() {
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      AgentComposer.Composer agentWrapper =
          agentComposer.forAgent(AgentFixture.createDefaultAgentService());
      endpointWrapper.withAgent(agentWrapper);
      DetectionInjectExpectation expectation =
          InjectExpectationFixture.createDefaultDetectionInjectExpectation();
      InjectExpectationComposer.Composer expectationWrapper =
          injectExpectationComposer.forExpectation(expectation).withAgent(agentWrapper);
      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withEndpoint(endpointWrapper)
              .withExpectation(expectationWrapper);
      scenarioComposer
          .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      List<EsInjectExpectation> results = injectExpectationHandler.fetch(null, 5000);

      assertThat(results).noneMatch(es -> es.getBase_id().equals(expectation.getId()));
    }

    @Test
    @DisplayName("Multi-batch cursor loop indexes all expectations without skips or duplicates")
    void multi_batch_cursor_no_skips_or_duplicates() {
      int total = 5;
      int batchSize = 2;
      Set<String> expectedIds = new HashSet<>();

      for (int i = 0; i < total; i++) {
        EndpointComposer.Composer ep =
            endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
        DetectionInjectExpectation exp =
            InjectExpectationFixture.createDefaultDetectionInjectExpectation();
        InjectExpectationComposer.Composer expWrapper =
            injectExpectationComposer.forExpectation(exp).withEndpoint(ep);
        InjectComposer.Composer inj =
            injectComposer.forInject(InjectFixture.getDefaultInject()).withExpectation(expWrapper);
        scenarioComposer
            .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
            .withInject(inj)
            .persist();
        expectedIds.add(exp.getId());
      }
      entityManager.flush();

      // Set distinct timestamps on expectations AND their injects so GREATEST is deterministic
      int i = 0;
      for (String id : expectedIds) {
        Instant ts = FROM.plusSeconds(++i);
        entityManager
            .createNativeQuery(
                "UPDATE injects_expectations SET inject_expectation_updated_at = :ts"
                    + " WHERE inject_expectation_id = :id")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
        entityManager
            .createNativeQuery(
                "UPDATE injects SET inject_updated_at = :ts WHERE inject_id = "
                    + "(SELECT inject_id FROM injects_expectations WHERE inject_expectation_id = :id)")
            .setParameter("ts", ts)
            .setParameter("id", id)
            .executeUpdate();
      }
      entityManager.flush();
      entityManager.clear();

      Set<String> collectedIds = new HashSet<>();
      Instant cursor = FROM;
      int iterations = 0;
      while (iterations < total + 2) {
        List<EsInjectExpectation> batch = injectExpectationHandler.fetch(cursor, batchSize);
        if (batch.isEmpty()) break;
        for (EsInjectExpectation es : batch) {
          assertThat(collectedIds.add(es.getBase_id()))
              .as("Duplicate: %s", es.getBase_id())
              .isTrue();
        }
        cursor = batch.getLast().getBase_updated_at();
        iterations++;
      }

      assertThat(collectedIds).containsExactlyInAnyOrderElementsOf(expectedIds);
    }
  }

  // ---------------------------------------------------------------------------
  // Finding
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("FindingHandler.findForIndexing")
  class FindingIndexing {

    @Test
    @DisplayName("Findings sharing one timestamp beyond a full batch are all served, none skipped")
    void given_timestampGroupLargerThanBatch_should_serveEveryFindingOfTheGroup() {
      // Arrange: three findings stamped with one timestamp, as one upsert transaction does
      List<String> findingIds = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        FindingComposer.Composer findingWrapper =
            findingComposer.forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle());
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withFinding(findingWrapper)
            .persist();
        findingIds.add(findingWrapper.get().getId());
      }
      entityManager.flush();
      Instant sharedTimestamp = PAST.truncatedTo(ChronoUnit.MILLIS);
      entityManager
          .createNativeQuery(
              "UPDATE findings SET finding_updated_at = :ts WHERE finding_id IN (:ids)")
          .setParameter("ts", sharedTimestamp)
          .setParameter("ids", findingIds)
          .executeUpdate();
      entityManager.clear();

      // Act: a batch of 2 ends inside the group, the next one resumes after its last id
      List<EsFinding> firstBatch = findingHandler.fetch(sharedTimestamp, null, 2);
      List<EsFinding> secondBatch =
          findingHandler.fetch(sharedTimestamp, firstBatch.getLast().getBase_id(), 2);

      // Assert
      assertThat(findingHandler.isKeysetPaged()).isTrue();
      assertThat(firstBatch)
          .extracting(EsFinding::getBase_updated_at)
          .as("the group sits at the cursor: the first batch is entirely inside it")
          .containsOnly(sharedTimestamp);
      assertThat(Stream.concat(firstBatch.stream(), secondBatch.stream()))
          .extracting(EsFinding::getBase_id)
          .as("every finding of the group, each once")
          .containsAll(findingIds)
          .doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("Finding without assets is indexed with an empty endpoint side")
    void given_findingWithoutAssets_should_indexWithEmptyEndpointSide() {
      FindingComposer.Composer findingWrapper =
          findingComposer.forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle());
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withFinding(findingWrapper);
      exerciseComposer
          .forExercise(ExerciseFixture.createDefaultExercise())
          .withInject(injectWrapper)
          .persist();
      entityManager.flush();
      entityManager.clear();

      List<EsFinding> results = findingHandler.fetch(FROM, 5000);

      String findingId = findingWrapper.get().getId();
      assertThat(results)
          .filteredOn(es -> es.getBase_id().equals(findingId))
          .singleElement()
          .satisfies(es -> assertThat(es.getBase_endpoint_side()).isEmpty());
    }

    @Test
    @DisplayName(
        "No inject nor simulation is a deletion dependency: deleting one keeps the finding, every"
            + " occurrence is a side")
    void given_occurrencesOnTwoInjects_should_keepThemOutOfTheDependencies() {
      // Arrange
      FindingComposer.Composer findingWrapper =
          findingComposer.forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle());
      InjectComposer.Composer ownInject =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withFinding(findingWrapper);
      Exercise ownSimulation =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(ownInject)
              .persist()
              .get();
      InjectComposer.Composer otherInject =
          injectComposer.forInject(InjectFixture.getDefaultInject());
      Exercise otherSimulation =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(otherInject)
              .persist()
              .get();
      findingOccurrenceComposer
          .forOccurrence(
              FindingOccurrenceFixture.createOccurrence(
                  findingWrapper.get(),
                  otherInject.get(),
                  Instant.now(),
                  FindingOccurrenceFixture.OTHER_FIELD))
          .persist();
      entityManager.flush();

      // Act
      EsFinding indexed = fetchIndexedFinding(findingWrapper.get().getId());

      // Assert: deleting an inject or a simulation leaves the finding in place (#7848, chunk 4)
      assertThat(indexed.getBase_dependencies())
          .doesNotContain(
              ownInject.get().getId(),
              ownSimulation.getId(),
              otherInject.get().getId(),
              otherSimulation.getId());
      assertThat(indexed.getBase_inject_side())
          .containsExactlyInAnyOrder(ownInject.get().getId(), otherInject.get().getId());
      assertThat(indexed.getBase_simulation_side())
          .containsExactlyInAnyOrder(ownSimulation.getId(), otherSimulation.getId());
    }

    @Test
    @DisplayName("The asset of the location is the only asset dependency and endpoint side")
    void given_findingLocatedOnAnAsset_should_dependOnThatAssetOnly() {
      // Arrange
      Asset locationAsset =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist().get();
      Finding finding = FindingFixture.createDefaultCveFindingWithRandomTitle();
      finding.setLocation(persistLocation(locationAsset, null));
      String findingId = persistFindingInSimulation(finding);

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getBase_dependencies()).containsExactly(locationAsset.getId());
      assertThat(indexed.getBase_endpoint_side()).containsExactly(locationAsset.getId());
    }

    @Test
    @DisplayName("The user of the location is a dependency: deleting it deletes the finding")
    void given_findingLocatedOnAUser_should_dependOnThatUser() {
      // Arrange
      User locationUser =
          userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
      Finding finding = FindingFixture.createDefaultCveFindingWithRandomTitle();
      finding.setLocation(persistLocation(null, locationUser));
      String findingId = persistFindingInSimulation(finding);

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getBase_dependencies()).containsExactly(locationUser.getId());
    }

    private FindingLocation persistLocation(Asset asset, User user) {
      FindingLocation location = new FindingLocation();
      location.setAsset(asset);
      location.setUser(user);
      location.setLocationKey(
          FindingLocationKeys.keyOf(
              asset != null ? asset.getId() : null, user != null ? user.getId() : null));
      entityManager.persist(location);
      return location;
    }

    @Test
    @DisplayName(
        "Every side of a finding is aggregated once, however its occurrences, assets and asset"
            + " groups combine")
    void given_occurrencesAssetsAndOverlappingAssetGroups_should_indexEachSideOnce() {
      // Arrange: two occurrences, two assets, and asset groups shared between the two injects -
      // the combination the indexing query used to multiply into one row per (occurrence,
      // scenario, asset, asset group)
      EndpointComposer.Composer endpointOne =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      EndpointComposer.Composer endpointTwo =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      FindingLocationComposer.Composer locationEndpointOne =
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withEndpoint(endpointOne);
      FindingLocationComposer.Composer locationEndpointTwo =
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withEndpoint(endpointTwo);
      // Both assets in the shared group, one asset in each of the others: the groups of the
      // finding are those of its assets, each listed once however many assets it holds
      AssetGroupComposer.Composer groupOwnOnly =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("own only"))
              .withAsset(endpointOne);
      AssetGroupComposer.Composer groupShared =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("shared"))
              .withAsset(endpointOne)
              .withAsset(endpointTwo);
      AssetGroupComposer.Composer groupOtherOnly =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("other only"))
              .withAsset(endpointTwo);
      FindingComposer.Composer findingWrapper =
          findingComposer
              .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
              .withLocation(locationEndpointOne);
      InjectComposer.Composer ownInject =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withFinding(findingWrapper)
              .withAssetGroup(groupOwnOnly)
              .withAssetGroup(groupShared);
      ExerciseComposer.Composer ownSimulation =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(ownInject);
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
              .withSimulation(ownSimulation)
              .persist()
              .get();
      InjectComposer.Composer otherInject =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withAssetGroup(groupShared)
              .withAssetGroup(groupOtherOnly);
      Exercise otherSimulation =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(otherInject)
              .persist()
              .get();
      findingOccurrenceComposer
          .forOccurrence(
              FindingOccurrenceFixture.createOccurrence(
                  findingWrapper.get(),
                  otherInject.get(),
                  Instant.now(),
                  FindingOccurrenceFixture.OTHER_FIELD))
          .persist();
      entityManager.flush();

      // Act
      EsFinding indexed = fetchIndexedFinding(findingWrapper.get().getId());

      // Assert
      // contains, not containsExactly: a dynamic group seeded in the shared test database may also
      // match these endpoints; the side is a set, so each group is listed once
      assertThat(indexed.getBase_asset_groups_side())
          .contains(groupOwnOnly.get().getId(), groupShared.get().getId());
      assertThat(indexed.getBase_endpoint_side())
          .containsExactlyInAnyOrder(endpointOne.get().getId());
      assertThat(indexed.getBase_inject_side())
          .containsExactlyInAnyOrder(ownInject.get().getId(), otherInject.get().getId());
      assertThat(indexed.getBase_simulation_side())
          .containsExactlyInAnyOrder(ownSimulation.get().getId(), otherSimulation.getId());
      assertThat(indexed.getBase_scenario_side()).containsExactly(scenario.getId());
      assertThat(indexed.getFinding_field())
          .containsExactlyInAnyOrder(findingWrapper.field(), FindingOccurrenceFixture.OTHER_FIELD);
      assertThat(indexed.getBase_dependencies())
          .as("the location assets delete the finding")
          .containsExactlyInAnyOrder(endpointOne.get().getId());
    }

    @Test
    @DisplayName(
        "The asset groups of a finding are those of its assets, static and dynamic, never the"
            + " groups its inject targeted")
    void given_injectTargetingOtherGroups_should_indexOnlyTheGroupsOfTheFindingAssets() {
      // Arrange: the finding hits asset A. A is listed in G1 and matched by the dynamic filter of
      // G3. The inject targets G1 and G2; G2 holds another asset only.
      // A is the only Linux asset of the test; B is a Windows asset
      EndpointComposer.Composer assetA =
          endpointComposer.forEndpoint(
              EndpointFixture.createDefaultLinuxEndpointWithArch(Endpoint.PLATFORM_ARCH.x86_64));
      EndpointComposer.Composer assetB =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint("asset B"));
      FindingLocationComposer.Composer locationAssetA =
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withEndpoint(assetA);
      FindingLocationComposer.Composer locationAssetB =
          findingLocationComposer
              .forFindingLocation(FindingLocationFixture.createDefaultLocation())
              .withEndpoint(assetB);
      AssetGroupComposer.Composer g1 =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("G1 static"))
              .withAsset(assetA);
      AssetGroupComposer.Composer g2 =
          assetGroupComposer
              .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("G2 targeted only"))
              .withAsset(assetB);
      Filters.Filter linux = new Filters.Filter();
      linux.setKey("endpoint_platform");
      linux.setMode(Filters.FilterMode.or);
      linux.setOperator(Filters.FilterOperator.eq);
      linux.setValues(List.of(Endpoint.PLATFORM_TYPE.Linux.name()));
      Filters.FilterGroup dynamicFilter = new Filters.FilterGroup();
      dynamicFilter.setMode(Filters.FilterMode.and);
      dynamicFilter.setFilters(List.of(linux));
      AssetGroupComposer.Composer g3 =
          assetGroupComposer.forAssetGroup(
              AssetGroupFixture.createAssetGroupWithDynamicFilter("G3 dynamic", dynamicFilter));
      FindingComposer.Composer findingWrapper =
          findingComposer
              .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
              .withLocation(locationAssetA);
      exerciseComposer
          .forExercise(ExerciseFixture.createDefaultExercise())
          .withInject(
              injectComposer
                  .forInject(InjectFixture.getDefaultInject())
                  .withFinding(findingWrapper)
                  .withAssetGroup(g1)
                  .withAssetGroup(g2))
          .persist();
      g3.persist();
      entityManager.flush();

      // Act
      EsFinding indexed = fetchIndexedFinding(findingWrapper.get().getId());

      // Assert
      // Other dynamic groups of the shared test database may match the Linux asset too: the
      // assertion is on the three groups this test owns
      assertThat(indexed.getBase_asset_groups_side())
          .as("G1 holds the asset, G3 matches it; G2 is only targeted by the inject")
          .contains(g1.get().getId(), g3.get().getId())
          .doesNotContain(g2.get().getId());
    }

    private String persistFindingInSimulation(Finding finding) {
      FindingComposer.Composer findingWrapper = findingComposer.forFinding(finding);
      exerciseComposer
          .forExercise(ExerciseFixture.createDefaultExercise())
          .withInject(
              injectComposer
                  .forInject(InjectFixture.getDefaultInject())
                  .withFinding(findingWrapper))
          .persist();
      entityManager.flush();
      return findingWrapper.get().getId();
    }

    private EsFinding fetchIndexedFinding(String findingId) {
      entityManager.clear();
      return findingHandler.fetch(FROM, 5000).stream()
          .filter(es -> es.getBase_id().equals(findingId))
          .findFirst()
          .orElseThrow();
    }

    @Test
    @DisplayName("Credentials are indexed masked, in the value and in the representative")
    void given_credentialsFinding_should_indexMaskedValueAndCurrentMaskingVersion() {
      // Arrange
      String findingId =
          persistFindingInSimulation(FindingFixture.createFindingCredentialsWithDistinctPassword());

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getFinding_value()).isEqualTo("admin:mo******");
      assertThat(indexed.getBase_representative()).isEqualTo("admin:mo******");
      assertThat(indexed.getFinding_masking_version())
          .isEqualTo(SensitiveValueMaskingUtils.MASKING_VERSION);
    }

    static Stream<Arguments> nonSensitiveFindings() {
      return Stream.of(
          Arguments.of("Text", FindingFixture.createDefaultTextFinding()),
          Arguments.of("CVE", FindingFixture.createDefaultCveFindingWithRandomTitle()),
          // Its recipe names a "key", but that key is a policy setting name, not a secret
          Arguments.of("PasswordPolicy", FindingFixture.createDefaultPasswordPolicyFinding()),
          // The value is the account name alone: nothing secret to mask
          Arguments.of(
              "KerberoastableAccount", FindingFixture.createDefaultKerberoastableAccountFinding()),
          Arguments.of(
              "AsreproastableAccount", FindingFixture.createDefaultAsreproastableAccountFinding()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nonSensitiveFindings")
    @DisplayName("Non-sensitive findings are indexed unchanged")
    void given_nonSensitiveFinding_should_indexValueUnchanged(String type, Finding finding) {
      // Arrange
      String cleartext = finding.getValue();
      String findingId = persistFindingInSimulation(finding);

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getFinding_value()).isEqualTo(cleartext);
      assertThat(indexed.getBase_representative()).isEqualTo(cleartext);
      assertThat(indexed.getFinding_masking_version())
          .isEqualTo(SensitiveValueMaskingUtils.MASKING_VERSION);
    }

    @Test
    @DisplayName("The indexed value is the stored displayed value, not a mask computed again")
    void given_storedDisplayedValue_should_indexItAsIs() {
      // Arrange
      String findingId = persistFindingInSimulation(FindingFixture.createDefaultTextFinding());
      String storedDisplay = "value as stored in finding_value_display";
      entityManager
          .createNativeQuery(
              "UPDATE findings SET finding_value_display = :display WHERE finding_id = :id")
          .setParameter("display", storedDisplay)
          .setParameter("id", findingId)
          .executeUpdate();

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getFinding_value()).isEqualTo(storedDisplay);
      assertThat(indexed.getBase_representative()).isEqualTo(storedDisplay);
    }

    @Test
    @DisplayName(
        "A row without a displayed value is masked from the cleartext, never indexed as is")
    void given_credentialsWithoutDisplayedValue_should_indexMaskedValue() {
      // Arrange
      String findingId =
          persistFindingInSimulation(FindingFixture.createFindingCredentialsWithDistinctPassword());
      // What a pod of the previous version writes during a rolling deploy
      entityManager
          .createNativeQuery(
              "UPDATE findings SET finding_value_display = NULL WHERE finding_id = :id")
          .setParameter("id", findingId)
          .executeUpdate();

      // Act
      EsFinding indexed = fetchIndexedFinding(findingId);

      // Assert
      assertThat(indexed.getFinding_value()).isEqualTo("admin:mo******");
      assertThat(indexed.getBase_representative()).isEqualTo("admin:mo******");
    }

    @Test
    @DisplayName(
        "A row without a displayed value and with a type this version does not know is masked"
            + " whole, without failing the batch")
    void given_unknownFindingTypeWithoutDisplayedValue_should_indexFullyMaskedValue() {
      // Arrange
      Finding finding = FindingFixture.createDefaultTextFinding();
      String findingId = persistFindingInSimulation(finding);
      String knownFindingId =
          persistFindingInSimulation(FindingFixture.createDefaultCveFindingWithRandomTitle());
      // The enum cannot carry an unknown type through JPA, and the column is left empty
      entityManager
          .createNativeQuery(
              "UPDATE findings SET finding_type = :type, finding_value_display = NULL"
                  + " WHERE finding_id = :id")
          .setParameter("type", "SomeFutureSecretType")
          .setParameter("id", findingId)
          .executeUpdate();

      // Act
      List<EsFinding> results = findingHandler.fetch(FROM, 5000);

      // Assert
      assertThat(results)
          .filteredOn(es -> es.getBase_id().equals(findingId))
          .singleElement()
          .satisfies(
              es -> {
                assertThat(es.getFinding_value()).isEqualTo("te******");
                assertThat(es.getBase_representative()).isEqualTo("te******");
              });
      assertThat(results).extracting(EsFinding::getBase_id).contains(knownFindingId);
    }
  }

  // ---------------------------------------------------------------------------
  // VulnerableEndpoint
  // ---------------------------------------------------------------------------

  @Nested
  @DisplayName("VulnerableEndpointHandler.findForIndexing")
  class VulnerableEndpointIndexing {

    @Test
    @DisplayName(
        "VulnerableEndpoint appears when only its CVE finding was updated after :from"
            + " (finding_updated_at cursor branch)")
    void given_onlyFindingRecentlyUpdated_should_reindexVulnerableEndpoint() {
      // Regression for the dashboard KPI stuck at 0: a new CVE finding must create/refresh the
      // vulnerable-endpoint doc even when neither the asset nor the exercise row was touched.
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      FindingComposer.Composer findingWrapper =
          findingComposer
              .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
              .withEndpoint(endpointWrapper);
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withFinding(findingWrapper);
      Exercise exercise =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(injectWrapper)
              .persist()
              .get();
      entityManager.flush();

      // Push asset and exercise into the past: the ONLY recent row is the finding itself
      pushEndpointToPast(endpointWrapper.get().getId());
      pushExerciseToPast(exercise.getId());
      entityManager
          .createNativeQuery(
              "UPDATE findings SET finding_updated_at = now() WHERE finding_id = :id")
          .setParameter("id", findingWrapper.get().getId())
          .executeUpdate();
      entityManager.flush();
      entityManager.clear();

      List<EsVulnerableEndpoint> results = vulnerableEndpointHandler.fetch(FROM, 5000);

      String expectedBaseId = endpointWrapper.get().getId() + "_" + exercise.getId();
      assertThat(results)
          .as("the vulnerable-endpoint doc must be produced from the finding timestamp alone")
          .anyMatch(es -> es.getBase_id().equals(expectedBaseId));
    }

    @Test
    @DisplayName("VulnerableEndpoint appears when its exercise was updated after :from")
    void vulnerable_endpoint_reindexed_when_exercise_updated() {
      // Arrange — endpoint with a CVE finding from an inject in an exercise
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      FindingComposer.Composer findingWrapper =
          findingComposer
              .forFinding(FindingFixture.createDefaultCveFindingWithRandomTitle())
              .withEndpoint(endpointWrapper);
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withFinding(findingWrapper);
      Exercise exercise =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(injectWrapper)
              .persist()
              .get();
      entityManager.flush();
      entityManager.clear();

      // Act
      List<EsVulnerableEndpoint> results = vulnerableEndpointHandler.fetch(FROM, 5000);

      // Assert — the endpoint+exercise combo must appear
      Endpoint endpoint = endpointWrapper.get();
      String expectedBaseId = endpoint.getId() + "_" + exercise.getId();
      assertThat(results).anyMatch(es -> es.getBase_id().equals(expectedBaseId));
    }
  }
}

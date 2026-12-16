package io.openaev.architecture;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.driver.EngineObjectMapperFactory;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.inject.InjectHandler;
import io.openaev.engine.model.scenario.ScenarioHandler;
import io.openaev.engine.model.simulation.SimulationHandler;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Pins the documents sent to the search engine, serialized as its driver writes them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Indexed documents keep their reference JSON")
class IndexedDocumentReferenceTest extends IntegrationTest {

  private static final int ALL = 5000;

  private final ObjectMapper engineMapper = EngineObjectMapperFactory.create();

  @Autowired private InjectHandler injectHandler;
  @Autowired private ScenarioHandler scenarioHandler;
  @Autowired private SimulationHandler simulationHandler;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private TagComposer tagComposer;

  @BeforeEach
  void setUp() {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    tagComposer.reset();
  }

  @Nested
  @DisplayName("Documents fetched for indexing")
  class Documents {

    @Test
    @Tag("rfc_oaev_0002_tst_021")
    @DisplayName("given a scenario with an inject, when fetched, then both documents match")
    void given_a_scenario_with_an_inject_should_send_the_reference_documents() throws Exception {
      // Arrange
      Instant before = justBefore();
      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withTag(tagComposer.forTag(TagFixture.getTagWithText("reference-indexed-tag")));
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
              .withInject(injectWrapper)
              .persist()
              .get();
      Inject inject = injectWrapper.get();
      flushAndClear();

      // Act
      String scenarioDocument = documentOf(scenarioHandler.fetch(before, ALL), scenario.getId());
      String injectDocument = documentOf(injectHandler.fetch(before, ALL), inject.getId());

      // Assert
      JsonReferenceFiles.assertSameJson("engine/scenario.json", scenarioDocument);
      JsonReferenceFiles.assertSameJson("engine/inject.json", injectDocument);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_021")
    @DisplayName("given a simulation, when fetched, then its document matches the reference")
    void given_a_simulation_should_send_the_reference_document() throws Exception {
      // Arrange
      Instant before = justBefore();
      Exercise simulation =
          exerciseComposer
              .forExercise(ExerciseFixture.createDefaultExercise())
              .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
              .persist()
              .get();
      flushAndClear();

      // Act
      String document = documentOf(simulationHandler.fetch(before, ALL), simulation.getId());

      // Assert
      JsonReferenceFiles.assertSameJson("engine/simulation.json", document);
    }
  }

  // Fetch only what the test writes, not every committed row of a shared database.
  private static Instant justBefore() {
    return Instant.now().minusSeconds(1);
  }

  private void flushAndClear() {
    entityManager.flush();
    entityManager.clear();
  }

  /** The document of the entity {@code id}, written as the search engine driver writes it. */
  private String documentOf(List<? extends EsBase> fetched, String id) throws Exception {
    EsBase document =
        fetched.stream()
            .filter(candidate -> id.equals(candidate.getBase_id()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no document fetched for " + id));
    return JsonReferenceFiles.indent(
        JsonReferenceFiles.withoutVolatileValues(engineMapper.writeValueAsString(document)));
  }
}

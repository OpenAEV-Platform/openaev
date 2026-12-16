package io.openaev.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Variable;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.VariableRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.fixtures.InjectorContractFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Imports a scenario and a simulation exported by the platform before the move to Jackson 3, frozen
 * in {@code importer-v1/import-*-ms001.json}: a bundle exported by an older release must still
 * import once the platform reads it with another mapper.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Bundles exported before the Jackson 3 migration still import")
class V1_ExportedBundleImportTest extends IntegrationTest {

  private static final String SCENARIO_BUNDLE =
      "src/test/resources/importer-v1/import-scenario-ms001.json";
  private static final String SIMULATION_BUNDLE =
      "src/test/resources/importer-v1/import-simulation-ms001.json";

  @Autowired private V1_DataImporter importer;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private VariableRepository variableRepository;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @BeforeEach
  void setUp() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    // The bundles name the built-in single email contract, which a platform registers at boot
    injectorContractFixture.getWellKnownSingleEmailContract();
  }

  private void importBundle(String path) throws IOException {
    JsonNode bundle = new ObjectMapper().readTree(Files.readString(Paths.get(path)));
    importer.importData(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        bundle,
        new HashMap<>(),
        null,
        null,
        null,
        null,
        Constants.IMPORTED_OBJECT_NAME_SUFFIX);
    entityManager.flush();
    entityManager.clear();
  }

  private List<Variable> variablesMatching(Predicate<Variable> owner) {
    return StreamSupport.stream(variableRepository.findAll().spliterator(), false)
        .filter(owner)
        .toList();
  }

  private void assertImportedInject(Collection<Inject> injects, String title) {
    assertThat(injects).hasSize(1);
    Inject inject = injects.iterator().next();
    assertThat(inject.getTitle()).isEqualTo(title);
    assertThat(inject.getContent().get("subject").asText()).isEqualTo("reference");
    assertThat(inject.getInjectorContract()).isPresent();
    assertThat(inject.getTags())
        .extracting(io.openaev.database.model.Tag::getName)
        .containsExactly(title + "-tag");
  }

  @Nested
  @DisplayName("Scenario bundle")
  class ScenarioBundle {

    @Test
    @Tag("rfc_oaev_0002_tst_027")
    @DisplayName("given a scenario exported on main, when imported, then it is created whole")
    void given_scenarioExportedOnMain_should_importScenario() throws Exception {
      // Act
      importBundle(SCENARIO_BUNDLE);

      // Assert
      Scenario scenario =
          StreamSupport.stream(scenarioRepository.findAll().spliterator(), false)
              .filter(
                  s -> s.getName().equals("ms001-scenario" + Constants.IMPORTED_OBJECT_NAME_SUFFIX))
              .findFirst()
              .orElseThrow();
      assertThat(scenario.getDescription()).isEqualTo("A crisis scenario for my enterprise");
      assertImportedInject(
          injectRepository.findByScenarioId(scenario.getId()), "ms001-scenario-inject");
      assertThat(tagRepository.findByNameIgnoreCase("ms001-scenario-inject-tag")).hasSize(1);
      assertThat(
              variablesMatching(
                  v -> v.getScenario() != null && v.getScenario().getId().equals(scenario.getId())))
          .extracting(Variable::getKey, Variable::getValue)
          .containsExactly(tuple("variable_key", "variable value"));
    }
  }

  @Nested
  @DisplayName("Simulation bundle")
  class SimulationBundle {

    @Test
    @Tag("rfc_oaev_0002_tst_027")
    @DisplayName("given a simulation exported on main, when imported, then it is created whole")
    void given_simulationExportedOnMain_should_importSimulation() throws Exception {
      // Act
      importBundle(SIMULATION_BUNDLE);

      // Assert
      Exercise simulation =
          StreamSupport.stream(exerciseRepository.findAll().spliterator(), false)
              .filter(
                  e ->
                      e.getName()
                          .equals("ms001-simulation" + Constants.IMPORTED_OBJECT_NAME_SUFFIX))
              .findFirst()
              .orElseThrow();
      assertThat(simulation.getDescription()).isEqualTo("A crisis exercise for my enterprise");
      assertImportedInject(
          injectRepository.findByExerciseId(simulation.getId()), "ms001-simulation-inject");
      assertThat(tagRepository.findByNameIgnoreCase("ms001-simulation-inject-tag")).hasSize(1);
      assertThat(
              variablesMatching(
                  v ->
                      v.getExercise() != null
                          && v.getExercise().getId().equals(simulation.getId())))
          .extracting(Variable::getKey, Variable::getValue)
          .containsExactly(tuple("variable_key", "variable value"));
    }
  }
}

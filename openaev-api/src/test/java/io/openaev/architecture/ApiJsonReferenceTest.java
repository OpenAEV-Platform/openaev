package io.openaev.architecture;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.TENANT_ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.finding.FindingApi.TENANT_FINDING_URI;
import static io.openaev.rest.inject.InjectApi.TENANT_INJECT_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.ExportFileNameUtils.EXERCISE_ENTRY;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.ZipUtils;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.FindingFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pins the JSON of key API responses, so a change of the JSON library or of its configuration that
 * changes what the front end or an API client receives fails here.
 *
 * <p>The comparison covers every key and value but not the order of the keys (see {@link
 * JsonReferenceFiles#assertSameJson}), and hides generated ids and current dates (see {@link
 * JsonReferenceFiles#withoutVolatileValues}). Every response is also checked for a {@code tenant}
 * or {@code tenant_id} key, which a mapper that ignores our annotations would expose.
 *
 * <p>The finding output belongs to the findings refactoring (#7848): a chunk of it that changes
 * that output on purpose records its reference again, as described in {@link JsonReferenceFiles}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("API responses keep their reference JSON")
class ApiJsonReferenceTest extends IntegrationTest {

  private static final String FOLDER = "api/";
  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private FindingComposer findingComposer;
  @Autowired private EndpointComposer endpointComposer;

  @BeforeEach
  void setUp() {
    tenantIsolationHelper.attachCurrentUserToTenant(TENANT);
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    tagComposer.reset();
    findingComposer.reset();
    endpointComposer.reset();
  }

  @Nested
  @DisplayName("Read endpoints")
  class ReadEndpoints {

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given a scenario, when read, then its JSON matches the reference")
    void given_a_scenario_should_return_the_reference_json() throws Exception {
      // Arrange
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.getScenario())
              .withInject(injectComposer.forInject(InjectFixture.getInjectWithoutContract()))
              .persist()
              .get();
      flushAndClear();

      // Act
      String json = read(TENANT_SCENARIO_URI + "/" + scenario.getId());

      // Assert
      assertMatchesReference("scenario.json", json);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given a simulation, when read, then its JSON matches the reference")
    void given_a_simulation_should_return_the_reference_json() throws Exception {
      // Arrange
      Exercise simulation = persistSimulation();

      // Act
      String json = read(TENANT_EXERCISE_URI + "/" + simulation.getId());

      // Assert
      assertMatchesReference("simulation.json", json);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given an inject of a simulation, when read, then its JSON matches the reference")
    void given_an_inject_should_return_the_reference_json() throws Exception {
      // Arrange
      Inject inject = persistSimulation().getInjects().getFirst();

      // Act
      String json = read(TENANT_INJECT_URI + "/" + inject.getId());

      // Assert
      assertMatchesReference("inject.json", json);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given an atomic testing, when read, then its JSON matches the reference")
    void given_an_atomic_testing_should_return_the_reference_json() throws Exception {
      // Arrange
      Inject atomicTesting =
          injectComposer.forInject(InjectFixture.getInjectWithoutContract()).persist().get();
      flushAndClear();

      // Act
      String json = read(TENANT_ATOMIC_TESTING_URI + "/" + atomicTesting.getId());

      // Assert
      assertMatchesReference("atomic-testing.json", json);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given a finding, when read, then its JSON matches the reference")
    void given_a_finding_should_return_the_reference_json() throws Exception {
      // Arrange
      Finding finding =
          findingComposer
              .forFinding(FindingFixture.createDefaultTextFinding())
              .withInject(injectComposer.forInject(InjectFixture.getInjectWithoutContract()))
              .withEndpoint(
                  endpointComposer.forEndpoint(EndpointFixture.createEndpoint("reference-host")))
              .withTag(tagComposer.forTag(TagFixture.getTagWithText("reference-finding-tag")))
              .persist()
              .get();
      flushAndClear();

      // Act
      String json = read(TENANT_FINDING_URI + "/" + finding.getId());

      // Assert
      assertMatchesReference("finding.json", json);
    }
  }

  @Nested
  @DisplayName("Export")
  class Export {

    @Test
    @Tag("rfc_oaev_0002_tst_001")
    @DisplayName("given a simulation, when exported, then the exported JSON matches the reference")
    void given_a_simulation_should_export_the_reference_json() throws Exception {
      // Arrange
      Exercise simulation = persistSimulation();

      // Act
      byte[] zip =
          mvc.perform(
                  get(tenantUri(TENANT_EXERCISE_URI) + "/" + simulation.getId() + "/export")
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsByteArray();
      String json = ZipUtils.getZipEntry(zip, EXERCISE_ENTRY, ZipUtils::streamToString);

      // Assert
      assertMatchesReference("simulation-export.json", json);
    }
  }

  private Exercise persistSimulation() {
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exercise.setName("reference-simulation");
    Exercise simulation =
        exerciseComposer
            .forExercise(exercise)
            .withInject(injectComposer.forInject(InjectFixture.getInjectWithoutContract()))
            .withTag(tagComposer.forTag(TagFixture.getTagWithText("reference-simulation-tag")))
            .persist()
            .get();
    flushAndClear();
    return simulation;
  }

  private void flushAndClear() {
    entityManager.flush();
    entityManager.clear();
  }

  private String read(String uriTemplate) throws Exception {
    return mvc.perform(get(tenantUri(uriTemplate)).accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private static void assertMatchesReference(String file, String json) {
    assertFalse(
        JsonReferenceFiles.exposesTenant(json),
        file + " exposes a tenant field, which no API response may carry");
    JsonReferenceFiles.assertSameJson(
        FOLDER + file, JsonReferenceFiles.indent(JsonReferenceFiles.withoutVolatileValues(json)));
  }
}

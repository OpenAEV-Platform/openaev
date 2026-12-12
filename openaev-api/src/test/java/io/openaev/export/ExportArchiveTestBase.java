package io.openaev.export;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.rest.inject.form.InjectIndividualExportRequestInput;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.DocumentComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.files.PlainTextFile;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/** Seeds the objects of the scenario, simulation and inject exports and downloads their archive. */
abstract class ExportArchiveTestBase extends IntegrationTest {

  protected static final String TARGET_ABSOLUTE = "/outside/notes.txt";
  protected static final String CONTENT = "content of the attached file";
  protected static final String DOCUMENT_TARGET = "document_target";

  @Autowired protected MockMvc mvc;
  @Autowired protected ObjectMapper mapper;
  @Autowired protected TenantScopedTransaction tenantTx;
  @Autowired protected ScenarioComposer scenarioComposer;
  @Autowired protected InjectComposer injectComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private DocumentComposer documentComposer;

  // Literal names, not the source constants: the test pins the names an archive carries.
  enum Kind {
    SCENARIO("scenario.json", "scenario_documents"),
    SIMULATION("exercise.json", "exercise_documents"),
    INJECT("injects.json", "inject_documents");

    final String jsonEntry;
    final String documentsField;

    Kind(String jsonEntry, String documentsField) {
      this.jsonEntry = jsonEntry;
      this.documentsField = documentsField;
    }
  }

  protected record Seeded(Kind kind, String exportedId) {}

  @BeforeEach
  void resetExportComposers() {
    scenarioComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    documentComposer.reset();
  }

  protected DocumentComposer.Composer document(String target, String content) {
    PlainTextFile file = new PlainTextFile(content, target);
    return documentComposer.forDocument(DocumentFixture.getDocument(file)).withInMemoryFile(file);
  }

  protected Seeded seed(Kind kind, String name, String target) {
    return seed(
        kind,
        name,
        injectComposer.forInject(InjectFixture.getDefaultInject()),
        document(target, CONTENT));
  }

  /** Seeds an inject and the documents in the object a kind exports. */
  protected Seeded seed(
      Kind kind,
      String name,
      InjectComposer.Composer inject,
      DocumentComposer.Composer... documents) {
    String exportedId;
    if (kind == Kind.SIMULATION) {
      // A simulation export bundles the documents of the simulation itself.
      Exercise exercise = ExerciseFixture.createDefaultCrisisExercise();
      exercise.setName(name);
      ExerciseComposer.Composer composer =
          exerciseComposer.forExercise(exercise).withInject(inject);
      Arrays.stream(documents).forEach(composer::withDocument);
      exportedId = composer.persist().get().getId();
    } else {
      Arrays.stream(documents).forEach(inject::withDocument);
      Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
      scenario.setName(name);
      String scenarioId =
          scenarioComposer.forScenario(scenario).withInject(inject).persist().get().getId();
      exportedId = kind == Kind.INJECT ? inject.get().getId() : scenarioId;
    }
    entityManager.flush();
    entityManager.clear();
    return new Seeded(kind, exportedId);
  }

  protected MockHttpServletResponse export(Seeded seeded) throws Exception {
    return switch (seeded.kind()) {
      case SCENARIO ->
          mvc.perform(get(SCENARIO_URI + "/" + seeded.exportedId() + "/export"))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse();
      case SIMULATION ->
          mvc.perform(get(EXERCISE_URI + "/" + seeded.exportedId() + "/export"))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse();
      case INJECT ->
          mvc.perform(
                  post(INJECT_URI + "/" + seeded.exportedId() + "/inject_export")
                      .content(mapper.writeValueAsString(new InjectIndividualExportRequestInput()))
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse();
    };
  }

  /** The route that imports the archive of a scenario or a simulation as a new object. */
  protected static String newObjectImportUri(Kind kind) {
    return (kind == Kind.SIMULATION ? EXERCISE_URI : SCENARIO_URI) + "/import";
  }

  protected void importArchive(String importUri, byte[] archive) throws Exception {
    entityManager.flush();
    entityManager.clear();
    mvc.perform(
            multipart(importUri)
                .file(new MockMultipartFile("file", "export.zip", "application/zip", archive))
                .with(csrf()))
        .andExpect(status().isOk());
  }
}

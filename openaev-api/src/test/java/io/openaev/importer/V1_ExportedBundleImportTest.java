package io.openaev.importer;

import static io.openaev.injectors.email.EmailContract.EMAIL_DEFAULT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Article;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.Variable;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.UserRepository;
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
 * A scenario and a simulation exported by the platform, frozen in {@code importer-v1/
 * import-*-ms001.json}: a bundle an earlier release exported keeps importing whole.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Exported bundles import whole")
class V1_ExportedBundleImportTest extends IntegrationTest {

  private static final String SCENARIO_BUNDLE =
      "src/test/resources/importer-v1/import-scenario-ms001.json";
  private static final String SIMULATION_BUNDLE =
      "src/test/resources/importer-v1/import-simulation-ms001.json";
  private static final String BUNDLE_DOCUMENT_NAME = "A document";

  @Autowired private V1_DataImporter importer;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private VariableRepository variableRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private UserRepository userRepository;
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
        // The bundle's document has no file in the archive: the import skips it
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

  private long bundleDocuments() {
    return StreamSupport.stream(documentRepository.findAll().spliterator(), false)
        .filter(document -> BUNDLE_DOCUMENT_NAME.equals(document.getName()))
        .count();
  }

  private void assertImportedInject(Collection<Inject> injects, String title) {
    assertThat(injects).hasSize(1);
    Inject inject = injects.iterator().next();
    assertThat(inject.getTitle()).isEqualTo(title);
    assertThat(inject.getDescription()).isEqualTo(title + " description");
    assertThat(inject.getCountry()).isEqualTo("France");
    assertThat(inject.getCity()).isEqualTo("Lyon");
    assertThat(inject.isEnabled()).isTrue();
    assertThat(inject.isAllTeams()).isFalse();
    assertThat(inject.getDependsDuration()).isEqualTo(120L);
    assertThat(inject.getContent().get("subject").asText()).isEqualTo("reference");
    assertThat(inject.getContent().get("body").asText()).isEqualTo("<p>reference</p>");
    assertThat(inject.getInjectorContract()).map(InjectorContract::getId).contains(EMAIL_DEFAULT);
    assertThat(inject.getTags())
        .extracting(io.openaev.database.model.Tag::getName)
        .containsExactly(title + "-tag");
    assertThat(inject.getDocuments()).isEmpty();
  }

  /** The bundle's team, its player and the player's organization, and its article. */
  private void assertImportedPeopleAndArticle(
      String prefix, Collection<Team> teams, Collection<Article> articles) {
    Team team =
        teamRepository
            .findByNameAndTenantIdIn(prefix + "-team", List.of(Tenant.DEFAULT_TENANT_UUID))
            .orElseThrow();
    assertThat(teams).extracting(Team::getId).containsExactly(team.getId());
    User player = userRepository.findByEmailIgnoreCase(prefix + "-player@openaev.io").orElseThrow();
    assertThat(team.getUsers()).extracting(User::getId).containsExactly(player.getId());
    assertThat(player.organizationOfTenant(Tenant.DEFAULT_TENANT_UUID).getName())
        .isEqualTo(prefix + "-organization");
    assertThat(articles)
        .extracting(Article::getName, article -> article.getChannel().getName())
        .containsExactly(tuple(prefix + "-article", prefix + "-channel"));
  }

  @Nested
  @DisplayName("Scenario bundle")
  class ScenarioBundle {

    @Test
    @Tag("rfc_oaev_0002_tst_027")
    @DisplayName("given an exported scenario, when imported, then every field is created")
    void given_exportedScenario_should_importEveryField() throws Exception {
      // Arrange
      long documentsBefore = bundleDocuments();

      // Act
      importBundle(SCENARIO_BUNDLE);

      // Assert
      Scenario scenario =
          StreamSupport.stream(scenarioRepository.findAll().spliterator(), false)
              .filter(
                  s ->
                      s.getName()
                          .equals("reference-scenario" + Constants.IMPORTED_OBJECT_NAME_SUFFIX))
              .findFirst()
              .orElseThrow();
      assertThat(scenario.getDescription()).isEqualTo("A crisis scenario for my enterprise");
      assertThat(scenario.getSubtitle()).isEqualTo("reference scenario subtitle");
      assertThat(scenario.getCategory()).isEqualTo("crisis-communication");
      assertThat(scenario.getMainFocus()).isEqualTo(Scenario.MAIN_FOCUS_INCIDENT_RESPONSE);
      assertThat(scenario.getSeverity()).isEqualTo(Scenario.SEVERITY.high);
      assertThat(scenario.getHeader()).isEqualTo("reference scenario header");
      assertThat(scenario.getFooter()).isEqualTo("reference scenario footer");
      assertThat(scenario.isLessonsEnabled()).isTrue();
      assertThat(scenario.isLessonsAnonymized()).isTrue();
      assertImportedInject(
          injectRepository.findByScenarioId(scenario.getId()), "reference-scenario-inject");
      assertThat(tagRepository.findByNameIgnoreCase("reference-scenario-inject-tag")).hasSize(1);
      assertImportedPeopleAndArticle(
          "reference-scenario", scenario.getTeams(), scenario.getArticles());
      assertThat(
              variablesMatching(
                  v -> v.getScenario() != null && v.getScenario().getId().equals(scenario.getId())))
          .extracting(Variable::getKey, Variable::getValue)
          .containsExactly(tuple("variable_key", "variable value"));
      assertThat(bundleDocuments()).isEqualTo(documentsBefore);
    }
  }

  @Nested
  @DisplayName("Simulation bundle")
  class SimulationBundle {

    @Test
    @Tag("rfc_oaev_0002_tst_027")
    @DisplayName("given an exported simulation, when imported, then every field is created")
    void given_exportedSimulation_should_importEveryField() throws Exception {
      // Arrange
      long documentsBefore = bundleDocuments();

      // Act
      importBundle(SIMULATION_BUNDLE);

      // Assert
      Exercise simulation =
          StreamSupport.stream(exerciseRepository.findAll().spliterator(), false)
              .filter(
                  e ->
                      e.getName()
                          .equals("reference-simulation" + Constants.IMPORTED_OBJECT_NAME_SUFFIX))
              .findFirst()
              .orElseThrow();
      assertThat(simulation.getDescription()).isEqualTo("A crisis exercise for my enterprise");
      assertThat(simulation.getSubtitle()).isEqualTo("reference simulation subtitle");
      assertThat(simulation.getCategory()).isEqualTo("crisis-communication");
      assertThat(simulation.getMainFocus()).isEqualTo(Scenario.MAIN_FOCUS_INCIDENT_RESPONSE);
      assertThat(simulation.getSeverity()).isEqualTo(Scenario.SEVERITY.high);
      assertThat(simulation.getHeader()).isEqualTo("reference simulation header");
      assertThat(simulation.getFooter()).isEqualTo("reference simulation footer");
      assertThat(simulation.isLessonsEnabled()).isTrue();
      assertThat(simulation.isLessonsAnonymized()).isTrue();
      assertImportedInject(
          injectRepository.findByExerciseId(simulation.getId()), "reference-simulation-inject");
      assertThat(tagRepository.findByNameIgnoreCase("reference-simulation-inject-tag")).hasSize(1);
      assertImportedPeopleAndArticle(
          "reference-simulation", simulation.getTeams(), simulation.getArticles());
      assertThat(
              variablesMatching(
                  v ->
                      v.getExercise() != null
                          && v.getExercise().getId().equals(simulation.getId())))
          .extracting(Variable::getKey, Variable::getValue)
          .containsExactly(tuple("variable_key", "variable value"));
      assertThat(bundleDocuments()).isEqualTo(documentsBefore);
    }
  }
}

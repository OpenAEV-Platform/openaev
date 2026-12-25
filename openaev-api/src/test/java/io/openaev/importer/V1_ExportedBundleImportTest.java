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
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.fixtures.InjectorContractFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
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
 * import-*-reference.json}: a bundle an earlier release exported keeps importing whole.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Exported bundles import whole")
class V1_ExportedBundleImportTest extends IntegrationTest {

  private static final String SCENARIO_BUNDLE =
      "src/test/resources/importer-v1/import-scenario-reference.json";
  private static final String SIMULATION_BUNDLE =
      "src/test/resources/importer-v1/import-simulation-reference.json";
  private static final String BUNDLE_DOCUMENT_NAME = "A document";

  @Autowired private V1_DataImporter importer;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TagRepository tagRepository;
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

  private <T> List<T> select(String jpql, Class<T> type, Object value) {
    return entityManager.createQuery(jpql, type).setParameter("value", value).getResultList();
  }

  private long bundleDocuments() {
    return select(
            "select count(d) from Document d where d.name = :value",
            Long.class,
            BUNDLE_DOCUMENT_NAME)
        .getFirst();
  }

  private void assertImportedInject(Collection<Inject> injects, String title, Team team) {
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
    assertThat(inject.getTeams()).extracting(Team::getId).containsExactly(team.getId());
  }

  /**
   * The bundle's team, its player and the player's organization, and its article.
   *
   * @return the imported team
   */
  private Team assertImportedPeopleAndArticle(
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
    return team;
  }

  @Nested
  @DisplayName("Scenario bundle")
  class ScenarioBundle {

    @Test
    @Tag("rfc_oaev_0002_tst_027")
    @DisplayName(
        "given an exported scenario, when imported, then its fields, inject, team, player, organization, article and variables are created")
    void given_exportedScenario_should_importItsContent() throws Exception {
      // Arrange
      long documentsBefore = bundleDocuments();

      // Act
      importBundle(SCENARIO_BUNDLE);

      // Assert
      Scenario scenario =
          select(
                  "select s from Scenario s where s.name = :value",
                  Scenario.class,
                  "reference-scenario" + Constants.IMPORTED_OBJECT_NAME_SUFFIX)
              .getFirst();
      assertThat(scenario.getDescription()).isEqualTo("A crisis scenario for my enterprise");
      assertThat(scenario.getSubtitle()).isEqualTo("reference scenario subtitle");
      assertThat(scenario.getCategory()).isEqualTo("crisis-communication");
      assertThat(scenario.getMainFocus()).isEqualTo(Scenario.MAIN_FOCUS_INCIDENT_RESPONSE);
      assertThat(scenario.getSeverity()).isEqualTo(Scenario.SEVERITY.high);
      assertThat(scenario.getHeader()).isEqualTo("reference scenario header");
      assertThat(scenario.getFooter()).isEqualTo("reference scenario footer");
      assertThat(scenario.isLessonsEnabled()).isTrue();
      assertThat(scenario.isLessonsAnonymized()).isTrue();
      Team team =
          assertImportedPeopleAndArticle(
              "reference-scenario", scenario.getTeams(), scenario.getArticles());
      assertImportedInject(
          injectRepository.findByScenarioId(scenario.getId()), "reference-scenario-inject", team);
      assertThat(tagRepository.findByNameIgnoreCase("reference-scenario-inject-tag")).hasSize(1);
      assertThat(
              select(
                  "select v from Variable v where v.scenario.id = :value",
                  Variable.class,
                  scenario.getId()))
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
    @DisplayName(
        "given an exported simulation, when imported, then its fields, inject, team, player, organization, article and variables are created")
    void given_exportedSimulation_should_importItsContent() throws Exception {
      // Arrange
      long documentsBefore = bundleDocuments();

      // Act
      importBundle(SIMULATION_BUNDLE);

      // Assert
      Exercise simulation =
          select(
                  "select e from Exercise e where e.name = :value",
                  Exercise.class,
                  "reference-simulation" + Constants.IMPORTED_OBJECT_NAME_SUFFIX)
              .getFirst();
      assertThat(simulation.getDescription()).isEqualTo("A crisis exercise for my enterprise");
      assertThat(simulation.getSubtitle()).isEqualTo("reference simulation subtitle");
      assertThat(simulation.getCategory()).isEqualTo("crisis-communication");
      assertThat(simulation.getMainFocus()).isEqualTo(Scenario.MAIN_FOCUS_INCIDENT_RESPONSE);
      assertThat(simulation.getSeverity()).isEqualTo(Scenario.SEVERITY.high);
      assertThat(simulation.getHeader()).isEqualTo("reference simulation header");
      assertThat(simulation.getFooter()).isEqualTo("reference simulation footer");
      assertThat(simulation.isLessonsEnabled()).isTrue();
      assertThat(simulation.isLessonsAnonymized()).isTrue();
      Team team =
          assertImportedPeopleAndArticle(
              "reference-simulation", simulation.getTeams(), simulation.getArticles());
      assertImportedInject(
          injectRepository.findByExerciseId(simulation.getId()),
          "reference-simulation-inject",
          team);
      assertThat(tagRepository.findByNameIgnoreCase("reference-simulation-inject-tag")).hasSize(1);
      assertThat(
              select(
                  "select v from Variable v where v.exercise.id = :value",
                  Variable.class,
                  simulation.getId()))
          .extracting(Variable::getKey, Variable::getValue)
          .containsExactly(tuple("variable_key", "variable value"));
      assertThat(bundleDocuments()).isEqualTo(documentsBefore);
    }
  }
}

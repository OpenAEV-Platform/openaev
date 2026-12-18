package io.openaev.rest.player;

import static io.openaev.api.url_access_token.UrlAccessTokenApi.URL_ACCESS_COOKIE_NAME;
import static io.openaev.utils.fixtures.UrlAccessTokenFixture.DEFAULT_RAW_TOKEN;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.ArticleRepository;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.integration.impl.injectors.channel.ChannelInjectorIntegrationFactory;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.BaseFile;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A caller on a url access token reads the player pages as a player, whatever the rights of the
 * user the token names: the observer routes accept a logged-in caller only. Logged in, the same
 * user reads every document and every lessons category. The token requests name the tenant of the
 * simulation in the path, the shape the platform emits; the routes that name no tenant refuse an
 * anonymous caller before any read ({@code PlayerDocumentsAnonymousRouteTest}). The class carries
 * no mock user, so the token requests are anonymous.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Player pages on the url access token of a user who also holds observer rights")
class PlayerUrlTokenReadsAsPlayerTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String PLAYER_API = "/api/tenants/" + TENANT + "/player";
  private static final String DOCUMENTS = PLAYER_API + "/{id}/documents";
  private static final String SIMULATION_DOCUMENTS = PLAYER_API + "/simulations/{id}/documents";
  private static final String SCENARIO_DOCUMENTS = PLAYER_API + "/scenarios/{id}/documents";
  private static final String FILE = DOCUMENTS + "/{documentId}/file";
  private static final String LESSONS_CATEGORIES =
      PLAYER_API + "/lessons/exercise/{id}/lessons_categories";
  private static final String DOCUMENT_IDS = "$[*].document_id";
  private static final String CATEGORY_IDS = "$[*].lessonscategory_id";

  /** The rights of the user the token names, beside playing the simulation and the scenario. */
  enum Rights {
    EVERY_RIGHT_IN_THE_TENANT,
    OBSERVER_GRANT
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private ChannelInjectorIntegrationFactory channelInjectorFactory;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private GrantComposer observerGrantComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer contractComposer;
  @Autowired private InjectStatusComposer statusComposer;
  @Autowired private LessonsCategoryComposer categoryComposer;
  @Autowired private UrlAccessTokenComposer tokenComposer;
  @Autowired private ArticleRepository articleRepository;
  @Autowired private LessonsCategoryRepository categoryRepository;
  @Autowired private UserRepository userRepository;

  private String playerId;
  private String simulationId;
  private String scenarioId;
  private String notPublishedArticleId;
  private String publishedDoc;
  private String notPublishedDoc;
  private String scenarioDoc;
  private String ownCategoryId;
  private String otherCategoryId;

  @BeforeEach
  void seedAPlayerAndTheTokenOfTheSimulation() {
    // Arrange
    List.of(userComposer, tenantGroupComposer, tenantRoleComposer, observerGrantComposer)
        .forEach(ComposerBase::reset);
    List.of(exerciseComposer, scenarioComposer, teamComposer, articleComposer, channelComposer)
        .forEach(ComposerBase::reset);
    List.of(documentComposer, injectComposer, contractComposer, statusComposer)
        .forEach(ComposerBase::reset);
    categoryComposer.reset();
    tokenComposer.reset();
    builtinConnectorRegistration.register(channelInjectorFactory, TENANT);
    User player = userComposer.forUser(UserFixture.getUser()).persist().get();
    tenantHelper.attachUserToTenant(player.getId(), TENANT);
    TeamComposer.Composer team =
        teamComposer.forTeam(TeamFixture.getTeam(player, "players", false));
    ArticleComposer.Composer published = article(FileFixture.getPlainTextFileContent());
    ArticleComposer.Composer notPublished = article(FileFixture.getPngGridFileContent());
    LessonsCategory ofTheTeam = LessonsCategoryFixture.createDefaultLessonsCategory();
    ofTheTeam.setTeams(new ArrayList<>(List.of(team.get())));
    LessonsCategoryComposer.Composer ownCategory = categoryComposer.forLessonsCategory(ofTheTeam);
    LessonsCategoryComposer.Composer otherCategory =
        categoryComposer.forLessonsCategory(LessonsCategoryFixture.createDefaultLessonsCategory());
    ExerciseComposer.Composer simulation =
        exerciseComposer
            .forExercise(ExerciseFixture.getExercise())
            .withTeam(team)
            .withTeamUsers()
            .withArticle(published)
            .withArticle(notPublished)
            .withInject(
                publish(published)
                    .withInjectStatus(
                        statusComposer.forInjectStatus(InjectStatusFixture.createSuccessStatus())))
            .withInject(publish(notPublished))
            .withLessonCategory(ownCategory)
            .withLessonCategory(otherCategory);
    published.get().setExercise(simulation.get());
    notPublished.get().setExercise(simulation.get());
    simulationId = simulation.persist().get().getId();
    ArticleComposer.Composer ofScenario = article(FileFixture.getBadCoffeeFileContent());
    scenarioId = scenarioOfPlayer(ofScenario, player);
    tokenComposer
        .forToken(UrlAccessTokenFixture.createValidToken(simulation.get(), player, PLAYER_API))
        .persist();
    playerId = player.getId();
    notPublishedArticleId = notPublished.get().getId();
    publishedDoc = published.get().getDocuments().getFirst().getId();
    notPublishedDoc = notPublished.get().getDocuments().getFirst().getId();
    scenarioDoc = ofScenario.get().getDocuments().getFirst().getId();
    ownCategoryId = ownCategory.get().getId();
    otherCategoryId = otherCategory.get().getId();
    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("on the url access token")
  class OnTheToken {

    @ParameterizedTest(name = "{0} as {1}")
    @CsvSource({
      DOCUMENTS + ", EVERY_RIGHT_IN_THE_TENANT",
      DOCUMENTS + ", OBSERVER_GRANT",
      SIMULATION_DOCUMENTS + ", EVERY_RIGHT_IN_THE_TENANT",
      SIMULATION_DOCUMENTS + ", OBSERVER_GRANT"
    })
    @DisplayName("given observer rights, should list the published documents only")
    void given_observerRights_should_listPublishedDocumentsOnly(String route, Rights rights)
        throws Exception {
      // Arrange
      grant(rights);
      assertThat(storedArticleDocuments()).containsExactly(notPublishedDoc);

      // Act
      MockHttpServletResponse response = onTheToken(get(route, simulationId));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath(DOCUMENT_IDS)
          .isArray()
          .contains(publishedDoc)
          .doesNotContain(notPublishedDoc);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Rights.class)
    @DisplayName("given observer rights, should not serve the documents of content not published")
    void given_observerRights_should_notServeTheDocumentsOfContentNotPublished(Rights rights)
        throws Exception {
      // Arrange
      grant(rights);

      // Act
      int status = onTheToken(get(FILE, simulationId, notPublishedDoc)).getStatus();

      // Assert
      assertThat(status).isEqualTo(404);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Rights.class)
    @DisplayName("given observer rights, should serve the documents of published content")
    void given_observerRights_should_serveTheDocumentsOfPublishedContent(Rights rights)
        throws Exception {
      // Arrange
      grant(rights);

      // Act
      int status = onTheToken(get(FILE, simulationId, publishedDoc)).getStatus();

      // Assert
      assertThat(status).isEqualTo(200);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Rights.class)
    @DisplayName("given observer rights, should list none of the scenario content documents")
    void given_observerRights_should_listNoneOfTheScenarioContentDocuments(Rights rights)
        throws Exception {
      // Arrange
      grant(rights);

      // Act
      MockHttpServletResponse response = onTheToken(get(SCENARIO_DOCUMENTS, scenarioId));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath(DOCUMENT_IDS)
          .isArray()
          .doesNotContain(scenarioDoc);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Rights.class)
    @DisplayName("given observer rights, should list the lessons categories of the own team only")
    void given_observerRights_should_listTheCategoriesOfTheOwnTeamOnly(Rights rights)
        throws Exception {
      // Arrange
      grant(rights);
      assertThat(storedCategory(otherCategoryId)).containsExactly(otherCategoryId);

      // Act
      MockHttpServletResponse response = onTheToken(get(LESSONS_CATEGORIES, simulationId));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath(CATEGORY_IDS)
          .isArray()
          .contains(ownCategoryId)
          .doesNotContain(otherCategoryId);
    }
  }

  @Nested
  @DisplayName("logged in as the same user")
  class LoggedIn {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Rights.class)
    @DisplayName("given observer rights, should list every document and lessons category")
    void given_observerRights_should_listEveryDocumentAndCategory(Rights rights) throws Exception {
      // Arrange
      grant(rights);
      testUserHolder.set(userRepository.findById(playerId).orElseThrow());
      testUserHolder.refreshSecurityContext();

      // Act
      MockHttpServletResponse ofSimulation =
          mvc.perform(get(DOCUMENTS, simulationId)).andReturn().getResponse();
      MockHttpServletResponse ofScenario =
          mvc.perform(get(SCENARIO_DOCUMENTS, scenarioId)).andReturn().getResponse();
      MockHttpServletResponse categories =
          mvc.perform(get(LESSONS_CATEGORIES, simulationId)).andReturn().getResponse();

      // Assert
      assertThat(List.of(ofSimulation.getStatus(), ofScenario.getStatus(), categories.getStatus()))
          .containsExactly(200, 200, 200);
      assertThatJson(ofSimulation.getContentAsString())
          .inPath(DOCUMENT_IDS)
          .isArray()
          .contains(publishedDoc, notPublishedDoc);
      assertThatJson(ofScenario.getContentAsString())
          .inPath(DOCUMENT_IDS)
          .isArray()
          .contains(scenarioDoc);
      assertThatJson(categories.getContentAsString())
          .inPath(CATEGORY_IDS)
          .isArray()
          .contains(ownCategoryId, otherCategoryId);
    }
  }

  // -- FIXTURES --

  private ArticleComposer.Composer article(BaseFile<?> file) {
    return articleComposer
        .forArticle(ArticleFixture.getArticleNoChannel())
        .withChannel(channelComposer.forChannel(ChannelFixture.getChannel()))
        .withDocument(
            documentComposer.forDocument(DocumentFixture.getDocument(file)).withInMemoryFile(file));
  }

  private InjectComposer.Composer publish(ArticleComposer.Composer article) {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(
            contractComposer
                .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
                .withArticle(article));
  }

  private String scenarioOfPlayer(ArticleComposer.Composer article, User player) {
    Team team =
        teamComposer
            .forTeam(TeamFixture.getTeam(player, "scenario players", false))
            .persist()
            .get();
    Scenario scenario = ScenarioFixture.getScenario();
    article.get().setScenario(scenario);
    ScenarioTeamUser teamUser = new ScenarioTeamUser();
    teamUser.setScenario(scenario);
    teamUser.setTeam(team);
    teamUser.setUser(player);
    scenario.setTeams(new ArrayList<>(List.of(team)));
    scenario.setTeamUsers(new ArrayList<>(List.of(teamUser)));
    return scenarioComposer.forScenario(scenario).withArticle(article).persist().get().getId();
  }

  /** A group of the tenant, holding the given rights, that the player belongs to. */
  private void grant(Rights rights) {
    Group group = TenantGroupFixture.getGroup();
    group.setUsers(new ArrayList<>(List.of(userRepository.findById(playerId).orElseThrow())));
    TenantGroupComposer.Composer composer = tenantGroupComposer.forGroup(group);
    switch (rights) {
      case EVERY_RIGHT_IN_THE_TENANT ->
          composer.withRole(
              tenantRoleComposer.forRole(TenantRoleFixture.getRole(Set.of(Capability.BYPASS))));
      case OBSERVER_GRANT -> {
        composer.withGrant(observerGrant(simulationId, Grant.GRANT_RESOURCE_TYPE.SIMULATION));
        composer.withGrant(observerGrant(scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO));
      }
    }
    composer.persist();
    entityManager.flush();
    entityManager.clear();
  }

  private GrantComposer.Composer observerGrant(String id, Grant.GRANT_RESOURCE_TYPE type) {
    return observerGrantComposer.forGrant(
        GrantFixture.getGrant(id, type, Grant.GRANT_TYPE.OBSERVER, null));
  }

  private MockHttpServletResponse onTheToken(MockHttpServletRequestBuilder request)
      throws Exception {
    return mvc.perform(request.cookie(new Cookie(URL_ACCESS_COOKIE_NAME, DEFAULT_RAW_TOKEN)))
        .andReturn()
        .getResponse();
  }

  /** The documents of the article no inject published, read in the scope of its tenant. */
  private List<String> storedArticleDocuments() {
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(TENANT),
        () ->
            articleRepository.findById(notPublishedArticleId).stream()
                .flatMap(article -> article.getDocuments().stream())
                .map(Document::getId)
                .toList());
  }

  /** The id of the lessons category when it exists, read in the scope of its tenant. */
  private List<String> storedCategory(String categoryId) {
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(TENANT),
        () ->
            categoryRepository.findById(categoryId).stream().map(LessonsCategory::getId).toList());
  }
}

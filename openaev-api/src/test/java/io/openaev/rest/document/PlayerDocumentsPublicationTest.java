package io.openaev.rest.document;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.ArticleRepository;
import io.openaev.database.repository.ChallengeRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.integration.impl.injectors.challenge.ChallengeInjectorIntegrationFactory;
import io.openaev.integration.impl.injectors.channel.ChannelInjectorIntegrationFactory;
import io.openaev.rest.inject.form.InjectUpdateStatusInput;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.BaseFile;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A player reads the documents of the content published to them: the articles of the channel
 * injects that ran and the challenges of their own challenge expectations. A caller who reads the
 * simulation or the scenario as the observer routes decide it reads every document. The list and
 * the download answer from the same set, on the tenant-prefixed and the non-prefixed routes.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Player documents: the documents of the content published to the player")
class PlayerDocumentsPublicationTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String API = "/api";
  private static final String TENANT_API = "/api/tenants/" + TENANT;
  private static final String DOCUMENTS = "/player/{id}/documents";
  private static final String SIMULATION_DOCUMENTS = "/player/simulations/{id}/documents";
  private static final String SCENARIO_DOCUMENTS = "/player/scenarios/{id}/documents";
  private static final String FILE = DOCUMENTS + "/{documentId}/file";
  private static final String OBSERVER_CHALLENGES = "/observer/simulations/{id}/challenges";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private ChannelInjectorIntegrationFactory channelInjectorFactory;
  @Autowired private ChallengeInjectorIntegrationFactory challengeInjectorFactory;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;
  @Autowired private ChallengeComposer challengeComposer;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer contractComposer;
  @Autowired private InjectStatusComposer statusComposer;
  @Autowired private InjectExpectationComposer expectationComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private ArticleRepository articleRepository;
  @Autowired private ChallengeRepository challengeRepository;
  @Autowired private InjectStatusRepository injectStatusRepository;
  @Autowired private InjectStatusService injectStatusService;

  private String simulationId;
  private String scenarioId;
  private String notPublishedArticleId;
  private String notPublishedChallengeId;
  private String scenarioArticleId;
  private String scenarioChallengeId;
  private String publishedArticleDoc;
  private String notPublishedArticleDoc;
  private String publishedChallengeDoc;
  private String notPublishedChallengeDoc;
  private String scenarioArticleDoc;
  private String scenarioChallengeDoc;

  @BeforeEach
  void seedPublishedAndNotPublishedContent() throws Exception {
    // Arrange
    List.of(exerciseComposer, scenarioComposer, teamComposer, articleComposer, channelComposer)
        .forEach(ComposerBase::reset);
    List.of(challengeComposer, documentComposer, injectComposer, contractComposer)
        .forEach(ComposerBase::reset);
    statusComposer.reset();
    expectationComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    builtinConnectorRegistration.register(channelInjectorFactory, TENANT);
    builtinConnectorRegistration.register(challengeInjectorFactory, TENANT);
    User player = testUserHolder.get();
    ArticleComposer.Composer published = article(FileFixture.getPlainTextFileContent());
    ArticleComposer.Composer notPublished = article(FileFixture.getPngGridFileContent());
    ChallengeComposer.Composer challengeSent = challenge(FileFixture.getPngSmileFileContent());
    ChallengeComposer.Composer challengeNotSent = challenge(FileFixture.getBeadFileContent());
    ExerciseComposer.Composer simulation =
        exerciseComposer
            .forExercise(ExerciseFixture.getExercise())
            .withTeam(teamComposer.forTeam(TeamFixture.getTeam(player, "players", false)))
            .withTeamUsers()
            .withArticle(published)
            .withArticle(notPublished)
            .withInject(publish(contract().withArticle(published)).withInjectStatus(sent()))
            .withInject(publish(contract().withArticle(notPublished)))
            .withInject(publish(contract().withChallenge(challengeNotSent)));
    published.get().setExercise(simulation.get());
    notPublished.get().setExercise(simulation.get());
    simulation.withInject(
        publish(contract().withChallenge(challengeSent))
            .withInjectStatus(sent())
            .withExpectation(
                expectationComposer.forExpectation(
                    InjectExpectationFixture.createChallengeInjectExpectation(
                        challengeSent.get(), player, simulation.get()))));
    simulationId = simulation.persist().get().getId();
    ArticleComposer.Composer ofScenario = article(FileFixture.getBadCoffeeFileContent());
    ChallengeComposer.Composer ofScenarioInject = challenge(FileFixture.getPlainTextFileContent());
    scenarioId = scenarioOfPlayer(ofScenario, ofScenarioInject, player);
    notPublishedArticleId = notPublished.get().getId();
    notPublishedChallengeId = challengeNotSent.get().getId();
    scenarioArticleId = ofScenario.get().getId();
    scenarioChallengeId = ofScenarioInject.get().getId();
    publishedArticleDoc = published.get().getDocuments().getFirst().getId();
    notPublishedArticleDoc = notPublished.get().getDocuments().getFirst().getId();
    publishedChallengeDoc = challengeSent.get().getDocuments().getFirst().getId();
    notPublishedChallengeDoc = challengeNotSent.get().getDocuments().getFirst().getId();
    scenarioArticleDoc = ofScenario.get().getDocuments().getFirst().getId();
    scenarioChallengeDoc = ofScenarioInject.get().getDocuments().getFirst().getId();
    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("A player with no right on the simulation or the scenario")
  class Player {

    @BeforeEach
    void joinTheTenant() {
      tenantHelper.attachCurrentUserToTenant(TENANT);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = {
          API + DOCUMENTS,
          TENANT_API + DOCUMENTS,
          API + SIMULATION_DOCUMENTS,
          TENANT_API + SIMULATION_DOCUMENTS
        })
    @DisplayName("given content not published yet, should list the published documents only")
    void given_contentNotPublished_should_listPublishedDocumentsOnly(String route)
        throws Exception {
      // Arrange
      assertThat(articleDocuments(notPublishedArticleId)).containsExactly(notPublishedArticleDoc);
      assertThat(challengeDocuments(notPublishedChallengeId))
          .containsExactly(notPublishedChallengeDoc);

      // Act
      MockHttpServletResponse response = list(route, simulationId);

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].document_id")
          .isArray()
          .contains(publishedArticleDoc, publishedChallengeDoc)
          .doesNotContain(notPublishedArticleDoc, notPublishedChallengeDoc);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {API + FILE, TENANT_API + FILE})
    @DisplayName("given content not published yet, should not serve its documents")
    void given_contentNotPublished_should_notServeItsDocuments(String route) throws Exception {
      // Act
      int ofArticle = download(route, notPublishedArticleDoc);
      int ofChallenge = download(route, notPublishedChallengeDoc);

      // Assert
      assertThat(List.of(ofArticle, ofChallenge)).containsExactly(404, 404);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {API + FILE, TENANT_API + FILE})
    @DisplayName("given published content, should serve its documents")
    void given_publishedContent_should_serveItsDocuments(String route) throws Exception {
      // Act
      int ofArticle = download(route, publishedArticleDoc);
      int ofChallenge = download(route, publishedChallengeDoc);

      // Assert
      assertThat(List.of(ofArticle, ofChallenge)).containsExactly(200, 200);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = {
          API + DOCUMENTS,
          TENANT_API + DOCUMENTS,
          API + SCENARIO_DOCUMENTS,
          TENANT_API + SCENARIO_DOCUMENTS
        })
    @DisplayName(
        "given a scenario, which runs no inject, should list none of its content documents")
    void given_scenario_should_listNoneOfItsContentDocuments(String route) throws Exception {
      // Arrange
      assertThat(articleDocuments(scenarioArticleId)).containsExactly(scenarioArticleDoc);
      assertThat(challengeDocuments(scenarioChallengeId)).containsExactly(scenarioChallengeDoc);

      // Act
      MockHttpServletResponse response = list(route, scenarioId);

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].document_id")
          .isArray()
          .doesNotContain(scenarioArticleDoc, scenarioChallengeDoc);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {TENANT_API + DOCUMENTS, API + SIMULATION_DOCUMENTS})
    @DisplayName(
        "given a channel inject whose status is set by hand, should list the documents of the sent articles only")
    void given_statusSetByHand_should_listTheDocumentsOfSentArticlesOnly(String route)
        throws Exception {
      // Arrange
      ArticleComposer.Composer sentArticle = article(FileFixture.getPlainTextFileContent());
      ArticleComposer.Composer setByHand = article(FileFixture.getPngGridFileContent());
      InjectComposer.Composer injectSetByHand = publish(contract().withArticle(setByHand));
      String simulation = simulationOfPlayer(sentArticle, setByHand, injectSetByHand);
      setStatusByHand(injectSetByHand.get().getId());
      assertThat(statusesWithNoSendDate(injectSetByHand.get().getId())).containsExactly("EXECUTED");

      // Act
      MockHttpServletResponse response = assertDoesNotThrow(() -> list(route, simulation));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].document_id")
          .isArray()
          .contains(sentArticle.get().getDocuments().getFirst().getId())
          .doesNotContain(setByHand.get().getDocuments().getFirst().getId());
    }

    @Test
    @DisplayName("given a simulation the caller does not play, should refuse its documents")
    void given_simulationNotPlayed_should_refuseItsDocuments() throws Exception {
      // Arrange
      String otherSimulation =
          exerciseComposer.forExercise(ExerciseFixture.getExercise()).persist().get().getId();
      entityManager.flush();

      // Act
      int status = list(TENANT_API + DOCUMENTS, otherSimulation).getStatus();

      // Assert
      assertThat(status).isEqualTo(403);
    }
  }

  @Nested
  @DisplayName("A caller who reads the simulation as the observer routes decide it")
  class Observer {

    @Test
    @DisplayName("given every right in the tenant, should list and serve every document")
    void given_everyRightInTheTenant_should_listAndServeEveryDocument() throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(TENANT, Set.of(Capability.BYPASS));

      // Act
      MockHttpServletResponse response = list(TENANT_API + DOCUMENTS, simulationId);

      // Assert
      assertEveryDocumentIsListedAndServed(response);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given an administrator, should list and serve every document")
    void given_administrator_should_listAndServeEveryDocument() throws Exception {
      // Act
      MockHttpServletResponse response = list(TENANT_API + DOCUMENTS, simulationId);

      // Assert
      assertEveryDocumentIsListedAndServed(response);
    }

    private void assertEveryDocumentIsListedAndServed(MockHttpServletResponse response)
        throws Exception {
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].document_id")
          .isArray()
          .contains(
              publishedArticleDoc,
              notPublishedArticleDoc,
              publishedChallengeDoc,
              notPublishedChallengeDoc);
      assertThat(download(TENANT_API + FILE, notPublishedArticleDoc)).isEqualTo(200);
    }
  }

  @Nested
  @DisplayName("A player holding every right on the platform, which no observer route counts here")
  class PlatformRightHolder {

    @Test
    @DisplayName("given every right on the platform only, should list the published documents only")
    void given_everyRightOnThePlatformOnly_should_listPublishedDocumentsOnly() throws Exception {
      // Arrange
      tenantHelper.attachCurrentUserToTenant(TENANT);
      grantEveryRightOnThePlatformToCaller();
      int observerRoute = list(TENANT_API + OBSERVER_CHALLENGES, simulationId).getStatus();

      // Act
      MockHttpServletResponse response = list(TENANT_API + DOCUMENTS, simulationId);

      // Assert
      assertThat(observerRoute).isEqualTo(403);
      assertThat(response.getStatus()).isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .inPath("$[*].document_id")
          .isArray()
          .contains(publishedArticleDoc, publishedChallengeDoc)
          .doesNotContain(notPublishedArticleDoc, notPublishedChallengeDoc);
    }
  }

  // -- FIXTURES --

  private ArticleComposer.Composer article(BaseFile<?> file) {
    return articleComposer
        .forArticle(ArticleFixture.getArticleNoChannel())
        .withChannel(channelComposer.forChannel(ChannelFixture.getChannel()))
        .withDocument(document(file));
  }

  private ChallengeComposer.Composer challenge(BaseFile<?> file) {
    return challengeComposer
        .forChallenge(ChallengeFixture.createDefaultChallenge())
        .withDocument(document(file));
  }

  private DocumentComposer.Composer document(BaseFile<?> file) {
    return documentComposer.forDocument(DocumentFixture.getDocument(file)).withInMemoryFile(file);
  }

  private InjectorContractComposer.Composer contract() {
    return contractComposer.forInjectorContract(
        InjectorContractFixture.createDefaultInjectorContract());
  }

  private InjectComposer.Composer publish(InjectorContractComposer.Composer contract) {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(contract);
  }

  private InjectStatusComposer.Composer sent() {
    return statusComposer.forInjectStatus(InjectStatusFixture.createSuccessStatus());
  }

  /**
   * A simulation the caller plays, with a channel inject sent and one whose status is set later.
   */
  private String simulationOfPlayer(
      ArticleComposer.Composer sentArticle,
      ArticleComposer.Composer otherArticle,
      InjectComposer.Composer otherInject) {
    ExerciseComposer.Composer simulation =
        exerciseComposer
            .forExercise(ExerciseFixture.getExercise())
            .withTeam(
                teamComposer.forTeam(TeamFixture.getTeam(testUserHolder.get(), "players", false)))
            .withTeamUsers()
            .withArticle(sentArticle)
            .withArticle(otherArticle)
            .withInject(publish(contract().withArticle(sentArticle)).withInjectStatus(sent()))
            .withInject(otherInject);
    sentArticle.get().setExercise(simulation.get());
    otherArticle.get().setExercise(simulation.get());
    return simulation.persist().get().getId();
  }

  /** Sets the status of the inject as a planner does by hand, through the service of the route. */
  private void setStatusByHand(String injectId) {
    InjectUpdateStatusInput input = new InjectUpdateStatusInput();
    input.setStatus(ExecutionStatus.EXECUTED.name());
    injectStatusService.updateInjectStatus(injectId, input);
  }

  /** The names of the statuses of the inject that carry no send date. */
  private List<String> statusesWithNoSendDate(String injectId) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(TENANT),
        () ->
            injectStatusRepository.findByInjectId(injectId).stream()
                .filter(status -> status.getTrackingSentDate() == null)
                .map(status -> status.getName().name())
                .toList());
  }

  private String scenarioOfPlayer(
      ArticleComposer.Composer article, ChallengeComposer.Composer challenge, User player) {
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
    return scenarioComposer
        .forScenario(scenario)
        .withArticle(article)
        .withInject(publish(contract().withChallenge(challenge)))
        .persist()
        .get()
        .getId();
  }

  /** A platform group, with no tenant, holding every right, that the caller belongs to. */
  private void grantEveryRightOnThePlatformToCaller() {
    Group group = PlatformGroupFixture.getPlatformGroup("every-right-" + UUID.randomUUID());
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "every-right-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    entityManager.flush();
    entityManager.clear();
    testUserHolder.refreshSecurityContext();
  }

  private MockHttpServletResponse list(String route, String parentId) throws Exception {
    return mvc.perform(get(route, parentId)).andReturn().getResponse();
  }

  private int download(String route, String documentId) throws Exception {
    return mvc.perform(get(route, simulationId, documentId)).andReturn().getResponse().getStatus();
  }

  /** The ids of the documents a row links, read in the scope of the tenant that owns it. */
  private List<String> storedDocuments(Supplier<List<Document>> documents) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(TENANT), () -> documents.get().stream().map(Document::getId).toList());
  }

  private List<String> articleDocuments(String articleId) {
    return storedDocuments(
        () -> articleRepository.findById(articleId).map(Article::getDocuments).orElse(List.of()));
  }

  private List<String> challengeDocuments(String challengeId) {
    return storedDocuments(
        () ->
            challengeRepository
                .findById(challengeId)
                .map(Challenge::getDocuments)
                .orElse(List.of()));
  }
}

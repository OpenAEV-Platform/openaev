package io.openaev.rest;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Variable;
import io.openaev.database.repository.ArticleRepository;
import io.openaev.database.repository.ChannelRepository;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.LessonsQuestionRepository;
import io.openaev.database.repository.VariableRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ArticleFixture;
import io.openaev.utils.fixtures.ChannelFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.LessonsQuestionFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.VariableFixture;
import io.openaev.utils.fixtures.composers.ArticleComposer;
import io.openaev.utils.fixtures.composers.ChannelComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.LessonsCategoryComposer;
import io.openaev.utils.fixtures.composers.LessonsQuestionsComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.VariableComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("children of a scenario or a simulation are listed through a parent of the scope")
class ScenarioSimulationChildScopeApiTest extends IntegrationTest {

  private static final Set<Capability> MANAGE_ASSESSMENT = Set.of(Capability.MANAGE_ASSESSMENT);

  /** The list routes that take a scenario or a simulation id. */
  private enum Listing {
    LESSONS_CATEGORIES("lessonscategory_id"),
    LESSONS_QUESTIONS("lessonsquestion_id"),
    CATEGORY_QUESTIONS("lessonsquestion_id"),
    VARIABLES("variable_id"),
    SIMULATION_VARIABLES("variable_id"),
    SCENARIO_ARTICLES("article_id"),
    SIMULATION_ARTICLES("article_id"),
    SCENARIO_CHANNELS("channel_id"),
    SIMULATION_CHANNELS("channel_id");

    final String idField;

    Listing(String idField) {
      this.idField = idField;
    }
  }

  /** The ids of the rows one tenant owns. */
  private static class Rows {
    String scenario;
    String simulation;
    String category;
    String question;
    String variable;
    String simulationVariable;
    String scenarioArticle;
    String simulationArticle;
    String scenarioChannel;
    String simulationChannel;
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private LessonsCategoryRepository categoryRepository;
  @Autowired private LessonsQuestionRepository questionRepository;
  @Autowired private VariableRepository variableRepository;
  @Autowired private ArticleRepository articleRepository;
  @Autowired private ChannelRepository channelRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;
  @Autowired private VariableComposer variableComposer;
  @Autowired private LessonsCategoryComposer categoryComposer;
  @Autowired private LessonsQuestionsComposer questionComposer;

  private String tenantA;
  private String tenantB;
  private Rows rowsA;
  private Rows rowsB;

  /** Every listing in both URL forms: the tenant of the path, then no tenant in the path. */
  private static Stream<Arguments> listingsInBothUrlForms() {
    return Stream.of(Listing.values())
        .flatMap(listing -> Stream.of(Arguments.of(listing, true), Arguments.of(listing, false)));
  }

  /** The caller is a member of tenant A only; both tenants own one parent of each kind. */
  @BeforeEach
  void seedTwoTenantsWithOneParentOfEachKind() throws Exception {
    scenarioComposer.reset();
    exerciseComposer.reset();
    articleComposer.reset();
    channelComposer.reset();
    variableComposer.reset();
    categoryComposer.reset();
    questionComposer.reset();
    tenantA = tenantHelper.createTenantWithCapabilities("child-scope-a", MANAGE_ASSESSMENT).getId();
    tenantB = tenantHelper.createTenant("child-scope-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    rowsA = seed(tenantA);
    rowsB = seed(tenantB);
    assertRowsOfBExist();
  }

  // -- routes --

  private String ofTenantA(String tenantUriTemplate) {
    return tenantUriTemplate.replace("{" + TENANT_ID_PATH_VARIABLE + "}", tenantA);
  }

  private String listingUri(Listing listing, boolean prefixed, Rows parent, String categoryId) {
    String scenario =
        (prefixed ? ofTenantA(TENANT_SCENARIO_URI) : SCENARIO_URI) + "/" + parent.scenario;
    String simulation =
        (prefixed ? ofTenantA(TENANT_EXERCISE_URI) : EXERCISE_URI) + "/" + parent.simulation;
    return switch (listing) {
      case LESSONS_CATEGORIES -> scenario + "/lessons_categories";
      case LESSONS_QUESTIONS -> scenario + "/lessons_questions";
      case CATEGORY_QUESTIONS ->
          scenario + "/lessons_categories/" + categoryId + "/lessons_questions";
      case VARIABLES -> scenario + "/variables";
      case SIMULATION_VARIABLES -> simulation + "/variables";
      case SCENARIO_ARTICLES -> scenario + "/articles";
      case SIMULATION_ARTICLES -> simulation + "/articles";
      case SCENARIO_CHANNELS -> scenario + "/channels";
      case SIMULATION_CHANNELS -> simulation + "/channels";
    };
  }

  private String childOf(Listing listing, Rows rows) {
    return switch (listing) {
      case LESSONS_CATEGORIES -> rows.category;
      case LESSONS_QUESTIONS, CATEGORY_QUESTIONS -> rows.question;
      case VARIABLES -> rows.variable;
      case SIMULATION_VARIABLES -> rows.simulationVariable;
      case SCENARIO_ARTICLES -> rows.scenarioArticle;
      case SIMULATION_ARTICLES -> rows.simulationArticle;
      case SCENARIO_CHANNELS -> rows.scenarioChannel;
      case SIMULATION_CHANNELS -> rows.simulationChannel;
    };
  }

  private MvcResult list(Listing listing, boolean prefixed, Rows parent) throws Exception {
    return mvc.perform(get(listingUri(listing, prefixed, parent, parent.category))).andReturn();
  }

  private void assertNotFoundAndNotListed(Listing listing, MvcResult result, Rows rows)
      throws Exception {
    assertEquals(404, result.getResponse().getStatus());
    assertFalse(result.getResponse().getContentAsString().contains(childOf(listing, rows)));
  }

  private void assertListsRow(Listing listing, MvcResult result, Rows rows) throws Exception {
    assertEquals(200, result.getResponse().getStatus());
    assertTrue(
        result
            .getResponse()
            .getContentAsString()
            .contains("\"" + listing.idField + "\":\"" + childOf(listing, rows) + "\""),
        "the row is listed under " + listing.idField);
  }

  // -- fixtures: parents and children through the composers --

  private Rows seed(String tenantId) throws Exception {
    Tenant tenant = new Tenant(tenantId);
    Rows rows = new Rows();
    Variable variable = VariableFixture.getDefaultVariable();
    ArticleComposer.Composer scenarioArticle = newArticle();
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.getScenario())
            .withTenant(tenant)
            .withArticle(scenarioArticle)
            .withVariable(variableComposer.forVariable(variable))
            .persist()
            .get();
    Variable simulationVariable = VariableFixture.getDefaultVariable();
    ArticleComposer.Composer simulationArticle = newArticle();
    ExerciseComposer.Composer simulation =
        exerciseComposer
            .forExercise(ExerciseFixture.getExercise())
            .withTenant(tenant)
            .withVariable(variableComposer.forVariable(simulationVariable))
            .withArticle(simulationArticle);
    simulationArticle.get().setExercise(simulation.get());
    Exercise exercise = simulation.persist().get();
    LessonsCategoryComposer.Composer category =
        categoryComposer
            .forLessonsCategory(LessonsCategoryFixture.createDefaultLessonsCategory())
            .withLessonsQuestion(
                questionComposer.forLessonsQuestion(
                    LessonsQuestionFixture.createDefaultLessonsQuestion()));
    category.get().setScenario(scenario);
    category.persist();
    rows.scenario = scenario.getId();
    rows.simulation = exercise.getId();
    rows.variable = variable.getId();
    rows.simulationVariable = simulationVariable.getId();
    rows.scenarioArticle = scenarioArticle.get().getId();
    rows.simulationArticle = simulationArticle.get().getId();
    rows.scenarioChannel = scenarioArticle.get().getChannel().getId();
    rows.simulationChannel = simulationArticle.get().getChannel().getId();
    rows.category = category.get().getId();
    rows.question = category.get().getQuestions().getFirst().getId();
    return rows;
  }

  private ArticleComposer.Composer newArticle() {
    return articleComposer
        .forArticle(ArticleFixture.getArticleNoChannel())
        .withChannel(channelComposer.forChannel(ChannelFixture.getChannel()));
  }

  // -- the rows of tenant B exist, read through the repositories in the scope of tenant B --

  private void assertRowsOfBExist() throws Exception {
    entityManager.flush();
    entityManager.clear();
    tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantB),
        () -> {
          assertEquals(1, found(categoryRepository.findAllById(List.of(rowsB.category))));
          assertEquals(1, found(questionRepository.findAllById(List.of(rowsB.question))));
          assertEquals(
              2,
              found(
                  variableRepository.findAllById(
                      List.of(rowsB.variable, rowsB.simulationVariable))));
          assertEquals(
              2,
              found(
                  articleRepository.findAllById(
                      List.of(rowsB.scenarioArticle, rowsB.simulationArticle))));
          assertEquals(
              2,
              found(
                  channelRepository.findAllById(
                      List.of(rowsB.scenarioChannel, rowsB.simulationChannel))));
          return null;
        });
  }

  private static int found(Iterable<?> rows) {
    return (int) StreamSupport.stream(rows.spliterator(), false).count();
  }

  // -- tests --

  @Nested
  @DisplayName("Refused: a parent outside the caller's scope")
  class Refused {

    @ParameterizedTest(name = "{0} prefixed={1}")
    @MethodSource("io.openaev.rest.ScenarioSimulationChildScopeApiTest#listingsInBothUrlForms")
    @DisplayName("a parent outside the caller's scope answers 404")
    void given_parentOutsideScope_should_answerNotFound(Listing listing, boolean prefixed)
        throws Exception {
      // Act
      MvcResult result = list(listing, prefixed, rowsB);

      // Assert
      assertNotFoundAndNotListed(listing, result, rowsB);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Listing.class)
    @DisplayName("the tenant of the path is the scope when the caller is a member of two tenants")
    void given_memberOfTwoTenants_should_scopeToTenantOfPath(Listing listing) throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(tenantB, MANAGE_ASSESSMENT);

      // Act
      MvcResult result = list(listing, true, rowsB);

      // Assert
      assertNotFoundAndNotListed(listing, result, rowsB);
    }

    @ParameterizedTest(name = "prefixed={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("a category of another scenario lists no questions under the scenario of the path")
    void given_categoryOfAnotherScenario_should_notListQuestions(boolean prefixed)
        throws Exception {
      // Arrange
      String uri = listingUri(Listing.CATEGORY_QUESTIONS, prefixed, rowsA, rowsB.category);

      // Act
      MvcResult result = mvc.perform(get(uri)).andReturn();

      // Assert
      assertNotFoundAndNotListed(Listing.CATEGORY_QUESTIONS, result, rowsB);
    }
  }

  @Nested
  @DisplayName("Accepted: a parent of the caller's scope")
  class Accepted {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Listing.class)
    @DisplayName("both tenants are in scope without a tenant in the path")
    void given_memberOfTwoTenants_should_listBothTenantsWithoutPrefix(Listing listing)
        throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(tenantB, MANAGE_ASSESSMENT);

      // Act
      MvcResult result = list(listing, false, rowsB);

      // Assert
      assertListsRow(listing, result, rowsB);
    }

    @ParameterizedTest(name = "{0} prefixed={1}")
    @MethodSource("io.openaev.rest.ScenarioSimulationChildScopeApiTest#listingsInBothUrlForms")
    @DisplayName("a parent of the scope lists its own children")
    void given_ownParent_should_listOwnChildren(Listing listing, boolean prefixed)
        throws Exception {
      // Act
      MvcResult result = list(listing, prefixed, rowsA);

      // Assert
      assertListsRow(listing, result, rowsA);
    }
  }
}

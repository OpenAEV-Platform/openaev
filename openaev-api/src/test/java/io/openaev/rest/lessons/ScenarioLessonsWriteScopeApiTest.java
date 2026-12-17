package io.openaev.rest.lessons;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.LessonsQuestionRepository;
import io.openaev.database.specification.LessonsQuestionSpecification;
import io.openaev.rest.lessons.form.LessonsCategoryTeamsInput;
import io.openaev.rest.lessons.form.LessonsCategoryUpdateInput;
import io.openaev.rest.lessons.form.LessonsQuestionCreateInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.LessonsQuestionFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.composers.LessonsCategoryComposer;
import io.openaev.utils.fixtures.composers.LessonsQuestionsComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("the scenario lessons write routes act only through a scenario of the scope")
class ScenarioLessonsWriteScopeApiTest extends IntegrationTest {

  private static final Set<Capability> MANAGE_ASSESSMENT = Set.of(Capability.MANAGE_ASSESSMENT);

  /** The four write routes that pair a category with the scenario of the path. */
  private enum Write {
    UPDATE_CATEGORY,
    DELETE_CATEGORY,
    UPDATE_CATEGORY_TEAMS,
    CREATE_QUESTION
  }

  /** What is stored for one category: its name, whether it exists, its teams and questions. */
  private record Stored(String name, boolean exists, int teams, int questions) {}

  private record Rows(String scenario, String category, String name, String team) {}

  @Autowired private MockMvc mvc;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private LessonsCategoryRepository categoryRepository;
  @Autowired private LessonsQuestionRepository questionRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private LessonsCategoryComposer categoryComposer;
  @Autowired private LessonsQuestionsComposer questionComposer;
  @Autowired private TeamComposer teamComposer;

  private String tenantA;
  private String tenantB;
  private Rows rowsA;
  private Rows rowsB;

  private static Stream<Arguments> writesInBothUrlForms() {
    return Stream.of(Write.values())
        .flatMap(write -> Stream.of(Arguments.of(write, true), Arguments.of(write, false)));
  }

  /**
   * The caller is a member of tenant A only; both tenants own one scenario with one category, and
   * one team.
   */
  @BeforeEach
  void seedTwoTenantsWithOneScenarioEach() throws Exception {
    scenarioComposer.reset();
    categoryComposer.reset();
    questionComposer.reset();
    teamComposer.reset();
    tenantA =
        tenantHelper.createTenantWithCapabilities("lessons-write-a", MANAGE_ASSESSMENT).getId();
    tenantB = tenantHelper.createTenant("lessons-write-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    rowsA = seed(tenantA);
    rowsB = seed(tenantB);
    assertEquals(new Stored(rowsB.name(), true, 0, 1), stored(tenantB, rowsB.category()));
  }

  private Rows seed(String tenantId) throws Exception {
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.getScenario())
            .withTenant(new Tenant(tenantId))
            .persist()
            .get();
    LessonsCategoryComposer.Composer category =
        categoryComposer
            .forLessonsCategory(LessonsCategoryFixture.createDefaultLessonsCategory())
            .withLessonsQuestion(
                questionComposer.forLessonsQuestion(
                    LessonsQuestionFixture.createDefaultLessonsQuestion()));
    category.get().setScenario(scenario);
    category.persist();
    String team =
        teamComposer
            .forTeam(TeamFixture.getDefaultTeam())
            .withTenant(new Tenant(tenantId))
            .persist()
            .get()
            .getId();
    return new Rows(scenario.getId(), category.get().getId(), category.get().getName(), team);
  }

  private MockHttpServletRequestBuilder request(Write write, boolean prefixed, Rows rows) {
    String scenarios =
        prefixed
            ? TENANT_SCENARIO_URI.replace("{" + TENANT_ID_PATH_VARIABLE + "}", tenantA)
            : SCENARIO_URI;
    String scenario = scenarios + "/" + rows.scenario();
    String category = scenario + "/lessons_categories/" + rows.category();
    return switch (write) {
      case UPDATE_CATEGORY -> put(category).content(updateInput());
      case DELETE_CATEGORY -> delete(category);
      case UPDATE_CATEGORY_TEAMS -> put(category + "/teams").content(teamsInput(rows.team()));
      case CREATE_QUESTION -> post(category + "/lessons_questions").content(questionInput());
    };
  }

  private MvcResult send(Write write, boolean prefixed, Rows rows) throws Exception {
    return mvc.perform(
            request(write, prefixed, rows).contentType(MediaType.APPLICATION_JSON).with(csrf()))
        .andReturn();
  }

  private static String updateInput() {
    LessonsCategoryUpdateInput input = new LessonsCategoryUpdateInput();
    input.setName("renamed");
    return asJsonString(input);
  }

  private static String teamsInput(String teamId) {
    LessonsCategoryTeamsInput input = new LessonsCategoryTeamsInput();
    input.setTeamIds(List.of(teamId));
    return asJsonString(input);
  }

  private static String questionInput() {
    LessonsQuestionCreateInput input = new LessonsQuestionCreateInput();
    input.setContent("a question");
    return asJsonString(input);
  }

  /** The rows of a tenant, read through the repositories in the scope of that tenant. */
  private Stored stored(String tenantId, String categoryId) throws Exception {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantId),
        () -> {
          LessonsCategory category = categoryRepository.findById(categoryId).orElse(null);
          int questions =
              questionRepository
                  .findAll(LessonsQuestionSpecification.fromCategory(categoryId))
                  .size();
          return category == null
              ? new Stored(null, false, 0, questions)
              : new Stored(category.getName(), true, category.getTeams().size(), questions);
        });
  }

  /** What the write stores on a category of the caller's scope. */
  private static Stored afterWrite(Write write, Stored before) {
    return switch (write) {
      case UPDATE_CATEGORY -> new Stored("renamed", true, before.teams(), before.questions());
      case DELETE_CATEGORY -> new Stored(null, false, 0, 0);
      case UPDATE_CATEGORY_TEAMS -> new Stored(before.name(), true, 1, before.questions());
      case CREATE_QUESTION ->
          new Stored(before.name(), true, before.teams(), before.questions() + 1);
    };
  }

  @Nested
  @DisplayName("Refused: a scenario outside the caller's scope")
  class Refused {

    @ParameterizedTest(name = "{0} prefixed={1}")
    @MethodSource("io.openaev.rest.lessons.ScenarioLessonsWriteScopeApiTest#writesInBothUrlForms")
    @DisplayName("a scenario outside the caller's scope answers 404 and its category is unchanged")
    void given_scenarioOutsideScope_should_answerNotFoundAndChangeNothing(
        Write write, boolean prefixed) throws Exception {
      // Arrange
      Stored before = stored(tenantB, rowsB.category());

      // Act
      MvcResult result = send(write, prefixed, rowsB);

      // Assert
      assertEquals(404, result.getResponse().getStatus());
      assertEquals(before, stored(tenantB, rowsB.category()));
    }
  }

  @Nested
  @DisplayName("Accepted: a scenario of the caller's scope")
  class Accepted {

    @ParameterizedTest(name = "{0} prefixed={1}")
    @MethodSource("io.openaev.rest.lessons.ScenarioLessonsWriteScopeApiTest#writesInBothUrlForms")
    @DisplayName("a scenario of the caller's scope accepts the same write and stores it")
    void given_ownScenario_should_acceptTheWrite(Write write, boolean prefixed) throws Exception {
      // Arrange
      Stored before = stored(tenantA, rowsA.category());

      // Act
      MvcResult result = send(write, prefixed, rowsA);

      // Assert
      assertEquals(200, result.getResponse().getStatus());
      assertEquals(afterWrite(write, before), stored(tenantA, rowsA.category()));
    }
  }
}

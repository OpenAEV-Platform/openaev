package io.openaev.rest.lessons_template;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.database.model.Capability;
import io.openaev.rest.lessons_template.form.LessonsTemplateCategoryInput;
import io.openaev.rest.lessons_template.form.LessonsTemplateQuestionInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@CoversTenantIsolation("lessons_templates")
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("lessons template categories and questions are listed through a template of the scope")
class LessonsTemplateChildScopeApiTest extends IntegrationTest {

  private static final Set<Capability> MANAGE_LESSONS = Set.of(Capability.MANAGE_LESSONS_LEARNED);
  private static final String CATEGORY_ID_FIELD = "$[*].lessonstemplatecategory_id";
  private static final String QUESTION_ID_FIELD = "$[*].lessonstemplatequestion_id";

  /** The three list routes of a template: its categories, its questions, a category's questions. */
  private enum Listing {
    CATEGORIES,
    TEMPLATE_QUESTIONS,
    CATEGORY_QUESTIONS
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private String templateA;
  private String templateB;
  private String categoryA;
  private String categoryB;
  private String questionA;
  private String questionB;

  @BeforeEach
  void seedTwoTenantsWithOneChainEach() throws Exception {
    tenantA = tenantHelper.createTenantWithCapabilities("lessons-child-a", MANAGE_LESSONS).getId();
    tenantB = tenantHelper.createTenant("lessons-child-b").getId();
    // The caller is a member of tenant A only.
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    templateA = seedTemplate(tenantA, "child-template-a");
    templateB = seedTemplate(tenantB, "child-template-b");
    categoryA = seedCategory(templateA, "child-category-a");
    categoryB = seedCategory(templateB, "child-category-b");
    questionA = seedQuestion(categoryA, "child-question-a");
    questionB = seedQuestion(categoryB, "child-question-b");
    // The rows of both chains exist, read without any scope.
    assertEquals(
        2L,
        count(
            "lessons_template_categories",
            "lessons_template_category_id IN ('" + categoryA + "','" + categoryB + "')"));
    assertEquals(
        2L,
        count(
            "lessons_template_questions",
            "lessons_template_question_id IN ('" + questionA + "','" + questionB + "')"));
  }

  // -- routes: prefixed or not --

  private String uri(Listing listing, boolean prefixed, String template, String category) {
    String root =
        prefixed ? "/api/tenants/" + tenantA + "/lessons_templates" : "/api/lessons_templates";
    String categories = root + "/" + template + "/lessons_template_categories";
    return switch (listing) {
      case CATEGORIES -> categories;
      case TEMPLATE_QUESTIONS -> root + "/" + template + "/lessons_template_questions";
      case CATEGORY_QUESTIONS -> categories + "/" + category + "/lessons_template_questions";
    };
  }

  private MvcResult list(Listing listing, boolean prefixed, String template, String category)
      throws Exception {
    return mvc.perform(get(uri(listing, prefixed, template, category))).andReturn();
  }

  private void assertListsNothingOf(MvcResult result, String category, String question)
      throws Exception {
    String body = result.getResponse().getContentAsString();
    assertFalse(body.contains(category), "the category is not listed");
    assertFalse(body.contains(question), "the question is not listed");
    assertEquals(404, result.getResponse().getStatus());
  }

  private void assertListsOnly(Listing listing, MvcResult result, String category, String question)
      throws Exception {
    assertEquals(200, result.getResponse().getStatus());
    String body = result.getResponse().getContentAsString();
    if (listing == Listing.CATEGORIES) {
      assertEquals(List.of(category), JsonPath.read(body, CATEGORY_ID_FIELD));
    } else {
      assertEquals(List.of(question), JsonPath.read(body, QUESTION_ID_FIELD));
    }
  }

  // -- the list routes: refusals --

  @ParameterizedTest(name = "{0} prefixed={1}")
  @CsvSource({
    "CATEGORIES,true",
    "CATEGORIES,false",
    "TEMPLATE_QUESTIONS,true",
    "TEMPLATE_QUESTIONS,false",
    "CATEGORY_QUESTIONS,true",
    "CATEGORY_QUESTIONS,false"
  })
  @DisplayName("a template outside the caller's scope lists nothing")
  void given_templateOutsideScope_should_notListChildren(Listing listing, boolean prefixed)
      throws Exception {
    // Arrange: the caller is a member of tenant A only
    // Act
    MvcResult result = list(listing, prefixed, templateB, categoryB);
    // Assert
    assertListsNothingOf(result, categoryB, questionB);
  }

  @ParameterizedTest(name = "prefixed={0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a category of another template lists no questions under the template of the path")
  void given_categoryOfAnotherTemplate_should_notListQuestions(boolean prefixed) throws Exception {
    // Arrange: the template of the path is in scope, the category belongs to another template
    // Act
    MvcResult result = list(Listing.CATEGORY_QUESTIONS, prefixed, templateA, categoryB);
    // Assert
    assertListsNothingOf(result, categoryB, questionB);
  }

  // -- the list routes: callers of several tenants and the platform admin --

  @ParameterizedTest(name = "{0}")
  @CsvSource({"CATEGORIES", "TEMPLATE_QUESTIONS", "CATEGORY_QUESTIONS"})
  @DisplayName("the tenant of the path is the scope when the caller is a member of two tenants")
  void given_memberOfTwoTenants_should_scopeToTenantOfPath(Listing listing) throws Exception {
    // Arrange
    tenantHelper.grantCapabilitiesInTenant(tenantB, MANAGE_LESSONS);
    // Act
    MvcResult result = list(listing, true, templateB, categoryB);
    // Assert
    assertListsNothingOf(result, categoryB, questionB);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"CATEGORIES", "TEMPLATE_QUESTIONS", "CATEGORY_QUESTIONS"})
  @DisplayName("control: both tenants are in scope without a tenant in the path")
  void given_memberOfTwoTenants_should_listBothTenantsWithoutPrefix(Listing listing)
      throws Exception {
    // Arrange
    tenantHelper.grantCapabilitiesInTenant(tenantB, MANAGE_LESSONS);
    // Act
    MvcResult result = list(listing, false, templateB, categoryB);
    // Assert
    assertListsOnly(listing, result, categoryB, questionB);
  }

  @ParameterizedTest(name = "prefixed={0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a platform admin lists no questions of a category of another template")
  @WithMockUser(isAdmin = true)
  void given_platformAdmin_should_followTemplateOfCategory(boolean prefixed) throws Exception {
    // Arrange
    tenantHelper.attachCurrentUserToTenant(tenantA);
    // Act
    MvcResult result = list(Listing.CATEGORY_QUESTIONS, prefixed, templateA, categoryB);
    // Assert
    assertListsNothingOf(result, categoryB, questionB);
  }

  // -- controls: the own chain --

  @ParameterizedTest(name = "{0} prefixed={1}")
  @CsvSource({
    "CATEGORIES,true",
    "CATEGORIES,false",
    "TEMPLATE_QUESTIONS,true",
    "TEMPLATE_QUESTIONS,false",
    "CATEGORY_QUESTIONS,true",
    "CATEGORY_QUESTIONS,false"
  })
  @DisplayName("control: a template of the scope lists its own rows")
  void given_ownTemplate_should_listOwnRows(Listing listing, boolean prefixed) throws Exception {
    // Arrange: the caller is a member of tenant A only
    // Act
    MvcResult result = list(listing, prefixed, templateA, categoryA);
    // Assert
    assertListsOnly(listing, result, categoryA, questionA);
  }

  // -- control: the update routes --

  @ParameterizedTest(name = "prefixed={0}")
  @ValueSource(booleans = {true, false})
  @DisplayName(
      "control: updates through a template outside the scope answer 404, the own chain 200")
  void given_updates_should_followTemplateOfPath(boolean prefixed) throws Exception {
    // Arrange
    LessonsTemplateCategoryInput categoryInput = new LessonsTemplateCategoryInput();
    categoryInput.setName("changed-category");
    categoryInput.setDescription("changed");
    categoryInput.setOrder(7);
    LessonsTemplateQuestionInput questionInput = new LessonsTemplateQuestionInput();
    questionInput.setContent("changed-question");
    questionInput.setExplanation("changed");
    questionInput.setOrder(7);
    String categoryUri = uri(Listing.CATEGORIES, prefixed, templateB, null) + "/" + categoryB;
    String questionUri =
        uri(Listing.CATEGORY_QUESTIONS, prefixed, templateB, categoryB) + "/" + questionB;
    String ownQuestionUri =
        uri(Listing.CATEGORY_QUESTIONS, prefixed, templateA, categoryA) + "/" + questionA;
    // Act
    mvc.perform(
            put(categoryUri)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(categoryInput))
                .with(csrf()))
        .andExpect(status().isNotFound());
    mvc.perform(
            put(questionUri)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(questionInput))
                .with(csrf()))
        .andExpect(status().isNotFound());
    mvc.perform(
            put(ownQuestionUri)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(questionInput))
                .with(csrf()))
        .andExpect(status().isOk());
    // Assert
    assertEquals(
        "child-category-b",
        text(
            "lessons_template_categories",
            "lessons_template_category_name",
            "lessons_template_category_id",
            categoryB));
    assertEquals(
        "child-question-b",
        text(
            "lessons_template_questions",
            "lessons_template_question_content",
            "lessons_template_question_id",
            questionB));
    assertEquals(
        "changed-question",
        text(
            "lessons_template_questions",
            "lessons_template_question_content",
            "lessons_template_question_id",
            questionA));
  }

  // -- fixtures, written by SQL as the platform does --

  private String seedTemplate(String tenantId, String name) {
    String id = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery(
            "INSERT INTO lessons_templates (lessons_template_id, lessons_template_name, lessons_template_description, tenant_id)"
                + " VALUES (:id, :name, :name, :tenant)")
        .setParameter("id", id)
        .setParameter("name", name)
        .setParameter("tenant", tenantId)
        .executeUpdate();
    return id;
  }

  private String seedCategory(String templateId, String name) {
    String id = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery(
            "INSERT INTO lessons_template_categories (lessons_template_category_id, lessons_template_category_name,"
                + " lessons_template_category_description, lessons_template_category_order, lessons_template_category_template)"
                + " VALUES (:id, :name, :name, 1, :template)")
        .setParameter("id", id)
        .setParameter("name", name)
        .setParameter("template", templateId)
        .executeUpdate();
    return id;
  }

  private String seedQuestion(String categoryId, String content) {
    String id = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery(
            "INSERT INTO lessons_template_questions (lessons_template_question_id, lessons_template_question_content,"
                + " lessons_template_question_explanation, lessons_template_question_order, lessons_template_question_category)"
                + " VALUES (:id, :content, :content, 1, :category)")
        .setParameter("id", id)
        .setParameter("content", content)
        .setParameter("category", categoryId)
        .executeUpdate();
    return id;
  }

  // -- the SQL checks, unscoped: these two tables carry no tenant column --

  private long count(String table, String condition) {
    entityManager.flush();
    return ((Number)
            entityManager
                .createNativeQuery("SELECT count(*) FROM " + table + " WHERE " + condition)
                .getSingleResult())
        .longValue();
  }

  private String text(String table, String column, String keyColumn, String key) {
    entityManager.flush();
    return (String)
        entityManager
            .createNativeQuery(
                "SELECT " + column + " FROM " + table + " WHERE " + keyColumn + " = :k")
            .setParameter("k", key)
            .getSingleResult();
  }
}

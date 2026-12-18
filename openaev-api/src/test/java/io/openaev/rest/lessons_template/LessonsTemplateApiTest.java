package io.openaev.rest.lessons_template;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.repository.LessonsTemplateCategoryRepository;
import io.openaev.database.repository.LessonsTemplateQuestionRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
class LessonsTemplateApiTest extends IntegrationTest {

  private static final String TEMPLATES_URI = "/api/tenants/{tenantId}/lessons_templates";
  private static final String CATEGORIES_URI =
      TEMPLATES_URI + "/{lessonsTemplateId}/lessons_template_categories";
  private static final String QUESTIONS_URI =
      CATEGORIES_URI + "/{lessonsTemplateCategoryId}/lessons_template_questions";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private LessonsTemplateCategoryRepository lessonsTemplateCategoryRepository;
  @Autowired private LessonsTemplateQuestionRepository lessonsTemplateQuestionRepository;
  @Autowired private EntityManager entityManager;

  @Nested
  @DisplayName("Delete a lessons template category")
  class DeleteCategory {

    @Test
    @DisplayName("Given a category with a question, should delete the category and its question")
    @WithMockUser(isAdmin = true)
    void given_categoryWithQuestion_should_deleteCategoryAndQuestion() throws Exception {
      // Arrange
      String tenantId = tenantHelper.createTenantWithCurrentUser("lessons-category-delete").getId();
      String templateId =
          create(
              post(TEMPLATES_URI, tenantId),
              Map.of("lessons_template_name", "template"),
              "$.lessonstemplate_id");
      String categoryId =
          create(
              post(CATEGORIES_URI, tenantId, templateId),
              Map.of("lessons_template_category_name", "category"),
              "$.lessonstemplatecategory_id");
      String questionId =
          create(
              post(QUESTIONS_URI, tenantId, templateId, categoryId),
              Map.of("lessons_template_question_content", "question"),
              "$.lessonstemplatequestion_id");
      // The deletion must start from a cold session, as in production
      entityManager.flush();
      entityManager.clear();

      // Act
      mvc.perform(delete(CATEGORIES_URI + "/{id}", tenantId, templateId, categoryId).with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertFalse(lessonsTemplateCategoryRepository.existsById(categoryId));
      assertFalse(lessonsTemplateQuestionRepository.existsById(questionId));
    }
  }

  private String create(
      MockHttpServletRequestBuilder request, Map<String, Object> body, String idPath)
      throws Exception {
    String response =
        mvc.perform(
                request
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(body))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, idPath);
  }
}

package io.openaev.architecture;

import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pins the error body of a request that fails validation. The fields of {@code ScenarioInput} carry
 * a JSON name that differs from their Java name ({@code scenario_name} for {@code name}): a mapper
 * that introspects the input differently names other fields in {@code errors.children}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Validation errors keep their reference JSON")
class ValidationErrorReferenceTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  @BeforeEach
  void setUp() {
    tenantIsolationHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
  }

  @Nested
  @DisplayName("Scenario creation")
  class ScenarioCreation {

    @Test
    @Tag("rfc_oaev_0002_tst_019")
    @DisplayName("given an invalid scenario body, when posted, then the error body matches")
    void given_an_invalid_body_should_return_the_reference_error() throws Exception {
      // Arrange
      String body = "{\"scenario_name\": \"\", \"scenario_mail_from_name\": \"two\\nlines\"}";

      // Act
      MockHttpServletResponse response =
          mvc.perform(
                  post(tenantUri(TENANT_SCENARIO_URI))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(body))
              .andReturn()
              .getResponse();

      // Assert
      String answer =
          "{\"status\": %d, \"body\": %s}".formatted(response.getStatus(), bodyOf(response));
      JsonReferenceFiles.assertSameJson(
          "api/scenario-validation-error.json",
          JsonReferenceFiles.indent(JsonReferenceFiles.withoutVolatileValues(answer)));
    }
  }

  /** The answer's body, or {@code null} when it has none, so the answer stays one JSON document. */
  private static String bodyOf(MockHttpServletResponse response) throws Exception {
    String body = response.getContentAsString(StandardCharsets.UTF_8);
    return body.isEmpty() ? "null" : body;
  }
}

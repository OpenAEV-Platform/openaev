package io.openaev.architecture;

import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Pins how the API answers a request body its input DTO does not fully match: a property the DTO
 * does not declare, and an enum value no constant matches. Both depend on the mapper's
 * deserialization settings, which a change of the JSON library can turn around.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Request bodies keep their reference answer")
class RequestBodyReferenceTest extends IntegrationTest {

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
    @Tag("rfc_oaev_0002_tst_029")
    @DisplayName(
        "given a property the input does not declare, when posted, then the answer matches")
    void given_an_undeclared_property_should_return_the_reference_answer() throws Exception {
      // Arrange
      String body = "{\"scenario_name\": \"reference-scenario\", \"scenario_undeclared\": 42}";

      // Act
      String answer = postScenario(body);

      // Assert
      assertMatchesReference("scenario-undeclared-property.json", answer);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_029")
    @DisplayName("given a severity no constant matches, when posted, then the answer matches")
    void given_an_unknown_enum_value_should_return_the_reference_answer() throws Exception {
      // Arrange
      String body =
          "{\"scenario_name\": \"reference-scenario\", \"scenario_severity\": \"extreme\"}";

      // Act
      String answer = postScenario(body);

      // Assert
      assertMatchesReference("scenario-unknown-severity.json", answer);
    }
  }

  /** The status and the body of the answer, as one JSON document. */
  private String postScenario(String body) throws Exception {
    MockHttpServletResponse response =
        mvc.perform(
                post(tenantUri(TENANT_SCENARIO_URI))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn()
            .getResponse();
    return "{\"status\": %d, \"body\": %s}".formatted(response.getStatus(), bodyOf(response));
  }

  private static void assertMatchesReference(String file, String answer) {
    assertFalse(
        JsonReferenceFiles.exposesTenant(answer),
        file + " exposes a tenant field, which no API response may carry");
    JsonReferenceFiles.assertSameJson(
        "api/" + file, JsonReferenceFiles.indent(JsonReferenceFiles.withoutVolatileValues(answer)));
  }

  /** The answer's body, or {@code null} when it has none, so the answer stays one JSON document. */
  private static String bodyOf(MockHttpServletResponse response) throws Exception {
    String body = response.getContentAsString(StandardCharsets.UTF_8);
    return body.isEmpty() ? "null" : body;
  }
}

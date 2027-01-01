package io.openaev.architecture;

import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Pins the API answer to an undeclared property and to an unknown enum value in a body. */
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
      String answer = PostedAnswers.answerTo(mvc, tenantUri(TENANT_SCENARIO_URI), body);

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
      String answer = PostedAnswers.answerTo(mvc, tenantUri(TENANT_SCENARIO_URI), body);

      // Assert
      assertMatchesReference("scenario-unknown-severity.json", answer);
    }
  }

  private static void assertMatchesReference(String file, String answer) {
    JsonReferenceFiles.assertSameOutboundJson("api/" + file, answer);
  }
}

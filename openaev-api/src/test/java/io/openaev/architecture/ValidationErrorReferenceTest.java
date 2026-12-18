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

/**
 * Pins the error body of a request that fails validation, field names included.
 *
 * <p>The messages are compared word for word because the form shows them as they are, and because
 * the top-level message is built from the JSON names of the fields. Their wording comes from the
 * validators, not from Jackson.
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
      String answer = PostedAnswers.answerTo(mvc, tenantUri(TENANT_SCENARIO_URI), body);

      // Assert
      JsonReferenceFiles.assertSameOutboundJson("api/scenario-validation-error.json", answer);
    }
  }
}

package io.openaev.rest.finding;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.FindingFixture.createDefaultTextFinding;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The type filter of the findings search: the column stores the enum constant name, the Findings
 * page sends the JSON value the facet counts by (#10415).
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Findings search by type")
class FindingTypeFilterApiTest extends IntegrationTest {

  private static final String FINDING_SEARCH_URI = "/api/findings/search";

  @Autowired private MockMvc mvc;
  @Autowired private FindingComposer findingComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  @BeforeEach
  void setUp() {
    tenantIsolationHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    findingComposer.reset();
    injectComposer.reset();
  }

  private static Finding findingOfType(ContractOutputType type, String value) {
    Finding finding = createDefaultTextFinding();
    finding.setType(type);
    finding.setName(type.getLabel());
    finding.setValue(value);
    return finding;
  }

  // The text search isolates the findings of a test from those other tests left in the database
  private void persistFindings(Finding... findings) {
    InjectComposer.Composer injectWrapper =
        injectComposer.forInject(InjectFixture.getDefaultInject()).persist();
    for (Finding finding : findings) {
      findingComposer.forFinding(finding).withInject(injectWrapper).persist();
    }
    entityManager.flush();
    entityManager.clear();
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "eq, portscan",
    "eq, PortsScan",
    "contains, portscan",
    "not_eq, text",
  })
  @DisplayName("Should return the ports scan findings for a filter on their JSON type value")
  void given_portscanTypeFilter_should_returnPortsScanFindings(
      Filters.FilterOperator operator, String value) throws Exception {
    // Arrange
    String marker = UUID.randomUUID().toString();
    persistFindings(
        findingOfType(ContractOutputType.PortsScan, marker + " 10.0.0.1:445 (microsoft-ds)"),
        findingOfType(ContractOutputType.PortsScan, marker + " 10.0.0.1:22 (ssh)"),
        findingOfType(ContractOutputType.Text, marker + " text"));
    SearchPaginationInput input =
        PaginationFixture.simpleSearchWithAndOperator("finding_type", value, operator);
    input.setTextSearch(marker);

    // Act
    ResultActions response = search(input);

    // Assert
    response
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].finding_type").value("portscan"))
        .andExpect(jsonPath("$.content[1].finding_type").value("portscan"));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"password_policy, PasswordPolicy", "action_output, ActionOutput"})
  @DisplayName("Should match every type whose JSON value differs from its constant name")
  void given_jsonTypeValue_should_returnFindingsOfThatType(String value, ContractOutputType type)
      throws Exception {
    // Arrange
    String marker = UUID.randomUUID().toString();
    persistFindings(findingOfType(type, marker + " value"));
    SearchPaginationInput input =
        PaginationFixture.simpleSearchWithAndOperator(
            "finding_type", value, Filters.FilterOperator.eq);
    input.setTextSearch(marker);

    // Act & Assert
    search(input)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].finding_type").value(value));
  }

  private ResultActions search(SearchPaginationInput input) throws Exception {
    return mvc.perform(
        post(FINDING_SEARCH_URI)
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }
}

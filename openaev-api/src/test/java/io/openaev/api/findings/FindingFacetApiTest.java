package io.openaev.api.findings;

import static io.openaev.api.findings.FindingFacetApi.TENANT_FINDING_FACETS_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.FindingFixture.createDefaultCveFindingWithRandomTitle;
import static io.openaev.utils.fixtures.FindingFixture.createDefaultTextFinding;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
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
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Finding facet counts API")
class FindingFacetApiTest extends IntegrationTest {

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

  // The text search isolates the findings of a test from those other tests left in the database
  private void persistFindings(String tenantId, String marker, Finding... findings) {
    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withTenant(new Tenant(tenantId))
            .persist();
    for (Finding finding : findings) {
      finding.setValue(marker + "-" + UUID.randomUUID());
      findingComposer.forFinding(finding).withInject(injectWrapper).persist();
    }
    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("When counting the findings per type")
  class WhenCountingPerType {

    @Test
    @DisplayName("Should count each type under the other filters, the type filter left out")
    void given_typeFilter_should_countEveryType() throws Exception {
      // Arrange
      String marker = UUID.randomUUID().toString();
      persistFindings(
          Tenant.DEFAULT_TENANT_UUID,
          marker,
          createDefaultTextFinding(),
          createDefaultTextFinding(),
          createDefaultCveFindingWithRandomTitle());
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "finding_type", "cve", Filters.FilterOperator.eq);
      input.setTextSearch(marker);

      // Act
      ResultActions response = countFacets(Tenant.DEFAULT_TENANT_UUID, input);

      // Assert
      response
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.types.text").value(2))
          .andExpect(jsonPath("$.types.cve").value(1));
    }
  }

  @Nested
  @DisplayName("Tenant isolation")
  @WithMockUser
  class TenantIsolation {

    @Test
    @DisplayName("Should not count the findings of another tenant")
    void given_findingsOfTenantX_should_countNoneInTenantY() throws Exception {
      // Arrange
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.ACCESS_FINDINGS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_FINDINGS));
      String marker = UUID.randomUUID().toString();
      persistFindings(tenantX.getId(), marker, createDefaultTextFinding());
      SearchPaginationInput input = PaginationFixture.simpleTextSearch(marker);

      // Act & Assert
      countFacets(tenantY.getId(), input)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.types.text").doesNotExist());
      // The caller of the first request stays loaded with the roles it holds in tenant Y only
      entityManager.clear();
      countFacets(tenantX.getId(), input)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.types.text").value(1));
    }
  }

  private ResultActions countFacets(String tenantId, SearchPaginationInput input) throws Exception {
    return mvc.perform(
        post(TENANT_FINDING_FACETS_URI, tenantId)
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }
}

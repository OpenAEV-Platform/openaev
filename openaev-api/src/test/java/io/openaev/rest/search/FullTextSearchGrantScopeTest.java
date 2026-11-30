package io.openaev.rest.search;

import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The full text search of a caller that holds no capability on scenarios reads the scenarios it is
 * granted, in each tenant of the request scope. A grant counts in the tenant of the group that
 * holds it: with a scope of tenants A and B, a scenario of B is found for a grant held through a
 * group of B, and not for a grant held through a group of A.
 */
@Transactional
@TestInstance(PER_CLASS)
@WithMockUser
@DisplayName("Full text search by grant, in a scope of several tenants")
class FullTextSearchGrantScopeTest extends IntegrationTest {

  private static final String TENANT_HEADER = "X-Tenant-Ids";
  // A word no other fixture uses: the search matches by prefix on each term.
  private static final String SEARCH_TERM = "Quillwortgrantscope";

  @Autowired private MockMvc mvc;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private String scenarioOfB;

  @BeforeEach
  void setUp() throws Exception {
    scenarioComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("search-grant-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("search-grant-b").getId();
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenario.setName(SEARCH_TERM + " crisis");
    scenario.setTenant(new Tenant(tenantB));
    scenarioOfB = scenarioComposer.forScenario(scenario).persist().get().getId();
    entityManager.flush();
    entityManager.clear();
  }

  @Test
  @DisplayName("given a grant held only through a group of A, should not return the scenario of B")
  void given_grantHeldOnlyThroughGroupOfA_should_notReturnTheScenarioOfB() throws Exception {
    // Arrange
    grantThroughGroupOf(tenantA);

    // Act
    ResultActions result = searchScenarios(tenantA + "," + tenantB);

    // Assert
    result.andExpect(jsonPath("$.content[*].id", not(hasItem(scenarioOfB))));
  }

  @Test
  @DisplayName("given a grant held through a group of B, should return the scenario of B")
  void given_grantHeldThroughGroupOfB_should_returnTheScenarioOfB() throws Exception {
    // Arrange
    grantThroughGroupOf(tenantB);

    // Act
    ResultActions result = searchScenarios(tenantA + "," + tenantB);

    // Assert
    result.andExpect(jsonPath("$.content[*].id", hasItem(scenarioOfB)));
  }

  // -- HELPERS --

  private ResultActions searchScenarios(String tenantIds) throws Exception {
    // A fixture leaves a tenant on the test thread; production starts a request with none.
    TenantContext.clearCurrentTenant();
    SearchPaginationInput input = PaginationFixture.getDefault().textSearch(SEARCH_TERM).build();
    return mvc.perform(
            post(GLOBAL_SEARCH_URI + "/" + Scenario.class.getName())
                .header(TENANT_HEADER, tenantIds)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());
  }

  /**
   * A group of the tenant, whose only member is the caller, with an observer grant on B's scenario.
   */
  private void grantThroughGroupOf(String tenantId) {
    Group group = TenantGroupFixture.getGroup("search-grant-" + UUID.randomUUID());
    group.setTenant(new Tenant(tenantId));
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    Grant grant =
        grantRepository.save(
            Grant.of(
                Grant.GRANT_TYPE.OBSERVER, saved, scenarioOfB, Grant.GRANT_RESOURCE_TYPE.SCENARIO));
    saved.getGrants().add(grant);
    groupRepository.save(saved);
    entityManager.flush();
    entityManager.clear();
  }
}

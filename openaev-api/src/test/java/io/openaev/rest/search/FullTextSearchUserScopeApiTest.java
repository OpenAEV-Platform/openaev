package io.openaev.rest.search;

import static io.openaev.config.TenantUriUtils.TENANT_BASE_PATH;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.USER_CLASS;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.countAll;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.filterOn;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.searchUsers;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.usersNamed;
import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.rest.search.FullTextSearchCallerTestHelper.Caller;
import io.openaev.rest.search.FullTextSearchUserTestHelper.Tenants;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The full text search of users answers with the members of the tenants of the request scope. The
 * caller holds the tenant users capability in tenant A only. Tenant B has a member of its own and a
 * member that also belongs to A, and holds a tag, a team and an organization of B.
 */
@Transactional
@TestInstance(PER_CLASS)
@WithMockUser
@DisplayName("Full text search of users, scoped to the members of the request's tenants")
class FullTextSearchUserScopeApiTest extends IntegrationTest {

  // A word no other fixture uses: the search matches by prefix on each term.
  private static final String SEARCH_TERM = "quillwortuserscope";

  /** The URL form of the request. */
  enum Form {
    PREFIXED_A,
    PLAIN
  }

  @Autowired private MockMvc mvc;
  @Autowired private FullTextSearchUserTestHelper helper;
  @Autowired private FullTextSearchCallerTestHelper callers;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private User memberOfA;
  private User memberOfB;
  private User memberOfAAndB;
  private Tag tagOfA;
  private Tag tagOfB;
  private Organization organizationOfB;
  private Map<String, String> linksOfA;
  private Map<String, String> linksOfB;
  private Map<String, User> users;

  @BeforeEach
  void setUp() throws Exception {
    helper.reset();
    callers.reset();
    Tenants tenants = helper.createTenantsWithCallerInA("user-scope");
    tenantA = tenants.a();
    tenantB = tenants.b();

    tagOfA = helper.persistTag(tenantA);
    tagOfB = helper.persistTag(tenantB);
    Organization organizationOfA = helper.persistOrganization(tenantA);
    organizationOfB = helper.persistOrganization(tenantB);
    memberOfA = helper.persistUser(SEARCH_TERM, "a", organizationOfA, List.of(), tenantA);
    memberOfB = helper.persistUser(SEARCH_TERM, "b", organizationOfB, List.of(tagOfB), tenantB);
    memberOfAAndB =
        helper.persistUser(
            SEARCH_TERM, "ab", organizationOfB, List.of(tagOfA, tagOfB), tenantA, tenantB);
    Team teamOfA = helper.persistTeam(tenantA, memberOfAAndB);
    Team teamOfB = helper.persistTeam(tenantB, memberOfAAndB);
    linksOfA =
        Map.of(
            "user_organization", organizationOfA.getId(),
            "user_tags", tagOfA.getId(),
            "user_teams", teamOfA.getId());
    linksOfB = Map.of("user_tags", tagOfB.getId(), "user_teams", teamOfB.getId());
    users = Map.of("memberOfA", memberOfA, "memberOfAAndB", memberOfAAndB);

    // The rows of B that the scope of A must not reach exist, and A holds none of them.
    assertThat(helper.isMember(memberOfA, tenantA)).isTrue();
    assertThat(helper.isMember(memberOfB, tenantA)).isFalse();
    assertThat(helper.isMember(memberOfAAndB, tenantB)).isTrue();
    assertThat(helper.tagIdsOf(memberOfAAndB, tenantB)).contains(tagOfB.getId());
    assertThat(helper.teamIdsOf(memberOfAAndB, tenantB)).contains(teamOfB.getId());
  }

  @Nested
  @DisplayName("Users and links of a tenant outside the scope")
  class Rule {

    private static Stream<Arguments> callersAndForms() {
      return Stream.of(Caller.values())
          .flatMap(caller -> Stream.of(Form.values()).map(form -> Arguments.of(caller, form)));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callersAndForms")
    @DisplayName("given a user of another tenant, should neither find it nor count it")
    void given_userOfAnotherTenant_should_neitherFindItNorCountIt(Caller caller, Form form)
        throws Exception {
      // Arrange
      callers.becomeCaller(caller, tenantA, tenantB);

      // Act
      ResultActions search = mvc.perform(searchUsers(uri(form), SEARCH_TERM, null));
      ResultActions counts = mvc.perform(countAll(uri(form), SEARCH_TERM));

      // Assert
      String found =
          search.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(found)
          .inPath("$.content[*].id")
          .isArray()
          .containsExactlyInAnyOrder(memberOfA.getId(), memberOfAAndB.getId());
      assertThatJson(found)
          .inPath("$.content[?(@.id=='" + memberOfAAndB.getId() + "')].tags[*]")
          .isArray()
          .containsExactlyInAnyOrder(tagOfA.getId());
      String counted =
          counts.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(counted).inPath("$['" + USER_CLASS + "'].count").isEqualTo(2);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callersAndForms")
    @DisplayName("given a filter naming an organization of another tenant, should find no user")
    void given_filterOnOrganizationOfAnotherTenant_should_findNoUser(Caller caller, Form form)
        throws Exception {
      // Arrange
      callers.becomeCaller(caller, tenantA, tenantB);
      Filters.FilterGroup filter =
          filterOn("user_organization", organizationOfB.getId(), Filters.FilterOperator.eq);

      // Act
      ResultActions result = mvc.perform(searchUsers(uri(form), SEARCH_TERM, filter));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(found).inPath("$.content").isArray().isEmpty();
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("linkFiltersAndOperators")
    @DisplayName(
        "given a filter naming a tag or a team of another tenant, should answer as if it matched no row")
    void given_filterOnLinkOfAnotherTenant_should_answerAsIfNoRowMatched(
        String filterKey, Filters.FilterOperator operator, Set<String> holders) throws Exception {
      // Arrange
      callers.becomeCaller(Caller.MEMBER_OF_A_AND_B, tenantA, tenantB);
      String idOfB = Objects.requireNonNull(linksOfB.get(filterKey));
      List<String> expectedIds = usersNamed(users, holders).stream().map(User::getId).toList();

      // Act
      ResultActions result =
          mvc.perform(searchUsers(SEARCH_TERM, filterOn(filterKey, idOfB, operator)));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(found)
          .inPath("$.content[*].id")
          .isArray()
          .containsExactlyInAnyOrderElementsOf(expectedIds);
    }

    /** The filter key, the operator, and the users holding no link of B that it selects. */
    private static Stream<Arguments> linkFiltersAndOperators() {
      Set<String> both = Set.of("memberOfA", "memberOfAAndB");
      return Stream.of(
          Arguments.of("user_tags", Filters.FilterOperator.eq, Set.of()),
          Arguments.of("user_tags", Filters.FilterOperator.not_eq, both),
          Arguments.of("user_teams", Filters.FilterOperator.eq, Set.of()),
          Arguments.of("user_teams", Filters.FilterOperator.not_eq, both));
    }
  }

  @Nested
  @DisplayName("Users and links of the request scope")
  class Controls {

    @ParameterizedTest(name = "{0}")
    @MethodSource("filtersOfA")
    @DisplayName("given a filter naming a link held in the scope, should find its holder")
    void given_filterOnLinkOfTheScope_should_findItsHolder(String filterKey, String holder)
        throws Exception {
      // Arrange
      String id = Objects.requireNonNull(linksOfA.get(filterKey));
      User expected = usersNamed(users, List.of(holder)).getFirst();

      // Act
      ResultActions result =
          mvc.perform(searchUsers(SEARCH_TERM, filterOn(filterKey, id, Filters.FilterOperator.eq)));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(found)
          .inPath("$.content[*].id")
          .isArray()
          .containsExactlyInAnyOrder(expected.getId());
    }

    private static Stream<Arguments> filtersOfA() {
      return Stream.of(
          Arguments.of("user_organization", "memberOfA"),
          Arguments.of("user_tags", "memberOfAAndB"),
          Arguments.of("user_teams", "memberOfAAndB"));
    }

    @Test
    @DisplayName("given a caller of A and B with the capability in both, should find both")
    void given_callerOfBothTenants_should_findBothOnThePlainForm() throws Exception {
      // Arrange
      tenantHelper.attachCurrentUserToTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(
          tenantB, Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));

      // Act
      ResultActions search = mvc.perform(searchUsers(SEARCH_TERM, null));
      ResultActions counts = mvc.perform(countAll(GLOBAL_SEARCH_URI, SEARCH_TERM));

      // Assert
      String found =
          search.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(found)
          .inPath("$.content[*].id")
          .isArray()
          .containsExactlyInAnyOrder(memberOfA.getId(), memberOfB.getId(), memberOfAAndB.getId());
      assertThatJson(found).inPath("$.content[*].tags[*]").isArray().contains(tagOfB.getId());
      String counted =
          counts.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertThatJson(counted).inPath("$['" + USER_CLASS + "'].count").isEqualTo(3);
    }
  }

  // -- HELPERS --

  private String uri(Form form) {
    return form == Form.PREFIXED_A
        ? GLOBAL_SEARCH_URI.replace("/api/", TENANT_BASE_PATH + tenantA + "/")
        : GLOBAL_SEARCH_URI;
  }
}

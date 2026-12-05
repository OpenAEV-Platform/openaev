package io.openaev.rest.search;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Group;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.search.FullTextSearchApi;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.OrganizationComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
  private static final String USER_CLASS = User.class.getName();

  /** The URL form of the request. */
  enum Form {
    PREFIXED_A,
    PLAIN
  }

  /** The caller, always a member of A with the users capability there. */
  enum Caller {
    MEMBER_OF_A,
    MEMBER_OF_A_AND_B,
    PLATFORM_ADMINISTRATOR,
    PLATFORM_BYPASS
  }

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EntityManager entityManager;
  @Autowired private UserComposer userComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private OrganizationComposer organizationComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private UserRepository userRepository;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private User memberOfA;
  private User memberOfB;
  private User memberOfAAndB;
  private Tag tagOfA;
  private Tag tagOfB;
  private Team teamOfA;
  private Team teamOfB;
  private Organization organizationOfA;
  private Organization organizationOfB;

  @BeforeEach
  void setUp() throws Exception {
    userComposer.reset();
    tagComposer.reset();
    teamComposer.reset();
    organizationComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    tenantA = tenantHelper.createTenant("user-scope-a").getId();
    tenantB = tenantHelper.createTenant("user-scope-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    tenantHelper.grantCapabilitiesInTenant(
        tenantA, Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));

    tagOfA = persistTag(tenantA);
    tagOfB = persistTag(tenantB);
    organizationOfA = persistOrganization(tenantA);
    organizationOfB = persistOrganization(tenantB);
    memberOfA = persistUser("a", organizationOfA, List.of(), tenantA);
    memberOfB = persistUser("b", organizationOfB, List.of(tagOfB), tenantB);
    memberOfAAndB = persistUser("ab", organizationOfB, List.of(tagOfA, tagOfB), tenantA, tenantB);
    teamOfA = persistTeam(tenantA, memberOfAAndB);
    teamOfB = persistTeam(tenantB, memberOfAAndB);
  }

  @Nested
  @DisplayName("RULE")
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
      becomeCaller(caller);
      assertFixtureRows();

      // Act
      ResultActions search = searchUsers(form, null);
      ResultActions counts = countAll(form);

      // Assert
      search.andExpect(status().isOk());
      search.andExpect(
          jsonPath(
              "$.content[*].id", containsInAnyOrder(memberOfA.getId(), memberOfAAndB.getId())));
      search.andExpect(
          jsonPath("$.content[?(@.id=='" + memberOfAAndB.getId() + "')].tags[*]")
              .value(containsInAnyOrder(tagOfA.getId())));
      counts.andExpect(status().isOk());
      counts.andExpect(jsonPath("$['" + USER_CLASS + "'].count").value(2));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callersAndForms")
    @DisplayName("given a filter naming an organization of another tenant, should find no user")
    void given_filterOnOrganizationOfAnotherTenant_should_findNoUser(Caller caller, Form form)
        throws Exception {
      // Arrange
      becomeCaller(caller);
      assertFixtureRows();

      // Act
      ResultActions result =
          searchUsers(form, filterOn("user_organization", organizationOfB.getId()));

      // Assert
      result.andExpect(status().isOk());
      result.andExpect(jsonPath("$.content", empty()));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("linkFiltersAndOperators")
    @DisplayName(
        "given a filter naming a tag or a team of another tenant, should answer as if it matched no row")
    void given_filterOnLinkOfAnotherTenant_should_answerAsIfNoRowMatched(
        String filterKey, Filters.FilterOperator operator) throws Exception {
      // Arrange
      becomeCaller(Caller.MEMBER_OF_A_AND_B);
      assertFixtureRows();
      String idOfB = "user_tags".equals(filterKey) ? tagOfB.getId() : teamOfB.getId();

      // Act
      ResultActions result = searchUsers(Form.PLAIN, filterOn(filterKey, idOfB, operator));

      // Assert
      result.andExpect(status().isOk());
      if (operator == Filters.FilterOperator.eq) {
        result.andExpect(jsonPath("$.content", empty()));
      } else {
        result.andExpect(
            jsonPath(
                "$.content[*].id", containsInAnyOrder(memberOfA.getId(), memberOfAAndB.getId())));
      }
    }

    private static Stream<Arguments> linkFiltersAndOperators() {
      return Stream.of("user_tags", "user_teams")
          .flatMap(
              key ->
                  Stream.of(Filters.FilterOperator.eq, Filters.FilterOperator.not_eq)
                      .map(operator -> Arguments.of(key, operator)));
    }
  }

  @Nested
  @DisplayName("CONTROLS")
  class Controls {

    @ParameterizedTest(name = "{0}")
    @MethodSource("filtersOfA")
    @DisplayName("given a filter naming a link held in the scope, should find its holder")
    void given_filterOnLinkOfTheScope_should_findItsHolder(String filterKey, String holder)
        throws Exception {
      // Arrange
      String id =
          switch (filterKey) {
            case "user_organization" -> organizationOfA.getId();
            case "user_tags" -> tagOfA.getId();
            default -> teamOfA.getId();
          };
      User expected = "memberOfA".equals(holder) ? memberOfA : memberOfAAndB;

      // Act
      ResultActions result = searchUsers(Form.PLAIN, filterOn(filterKey, id));

      // Assert
      result.andExpect(status().isOk());
      result.andExpect(jsonPath("$.content[*].id", containsInAnyOrder(expected.getId())));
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
      ResultActions search = searchUsers(Form.PLAIN, null);
      ResultActions counts = countAll(Form.PLAIN);

      // Assert
      search.andExpect(status().isOk());
      search.andExpect(
          jsonPath(
              "$.content[*].id",
              containsInAnyOrder(memberOfA.getId(), memberOfB.getId(), memberOfAAndB.getId())));
      search.andExpect(jsonPath("$.content[*].tags[*]", hasItem(tagOfB.getId())));
      counts.andExpect(status().isOk());
      counts.andExpect(jsonPath("$['" + USER_CLASS + "'].count").value(3));
    }
  }

  // -- FIXTURES --

  private Tag persistTag(String tenantId) {
    return tagComposer
        .forTag(TagFixture.getTagWithText("scope-" + UUID.randomUUID()))
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  private Organization persistOrganization(String tenantId) {
    return organizationComposer
        .forOrganization(OrganizationFixture.createOrganization())
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  private User persistUser(
      String label, Organization organization, List<Tag> tags, String... tenantIds) {
    UserComposer.Composer composer =
        userComposer
            .forUser(
                UserFixture.getUser("Scope", label, SEARCH_TERM + "." + label + "@example.com"))
            .withOrganization(organization);
    tags.forEach(tag -> composer.withTag(tagComposer.forTag(tag)));
    User user = composer.persist().get();
    for (String tenantId : tenantIds) {
      tenantHelper.attachUserToTenant(user.getId(), tenantId);
    }
    return user;
  }

  private Team persistTeam(String tenantId, User member) {
    Team team = TeamFixture.getTeam(member, "scope-" + UUID.randomUUID(), false);
    return teamComposer.forTeam(team).withTenant(new Tenant(tenantId)).persist().get();
  }

  private void becomeCaller(Caller caller) {
    User current = testUserHolder.get();
    switch (caller) {
      case MEMBER_OF_A -> {}
      case MEMBER_OF_A_AND_B -> tenantHelper.attachCurrentUserToTenant(tenantB);
      case PLATFORM_ADMINISTRATOR ->
          jdbcTemplate.update(
              "update users set user_admin = true where user_id = ?", current.getId());
      case PLATFORM_BYPASS -> grantPlatformBypass(current);
    }
    entityManager.flush();
    entityManager.clear();
    assertCaller(caller, current.getId());
  }

  private void grantPlatformBypass(User user) {
    Group group = PlatformGroupFixture.getPlatformGroup("scope-" + UUID.randomUUID());
    group.setUsers(List.of(user));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "scope-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
  }

  /** The caller is the kind the case says: the admin flag, the platform BYPASS, the tenants. */
  private void assertCaller(Caller caller, String userId) {
    Boolean admin =
        jdbcTemplate.queryForObject(
            "select user_admin from users where user_id = ?", Boolean.class, userId);
    assertEquals(caller == Caller.PLATFORM_ADMINISTRATOR, admin);
    assertEquals(
        caller == Caller.PLATFORM_BYPASS,
        userRepository.findById(userId).orElseThrow().hasPlatformBypass());
    Integer inB =
        jdbcTemplate.queryForObject(
            "select count(*) from users_tenants where user_id = ? and tenant_id = ?",
            Integer.class,
            userId,
            tenantB);
    assertEquals(caller == Caller.MEMBER_OF_A_AND_B ? 1 : 0, inB);
  }

  // -- HELPERS --

  /** The rows of B that the scope of A must not reach exist, and A holds none of them. */
  private void assertFixtureRows() {
    assertEquals(0, rows("users_tenants", memberOfB, "tenant_id", tenantA));
    assertEquals(1, rows("users_tenants", memberOfAAndB, "tenant_id", tenantB));
    assertEquals(1, rows("users_tags", memberOfAAndB, "tag_id", tagOfB.getId()));
    assertEquals(1, rows("users_teams", memberOfAAndB, "team_id", teamOfB.getId()));
  }

  private int rows(String table, User user, String column, String value) {
    Integer rows =
        jdbcTemplate.queryForObject(
            "select count(*) from " + table + " where user_id = ? and " + column + " = ?",
            Integer.class,
            user.getId(),
            value);
    return rows == null ? 0 : rows;
  }

  private static Filters.FilterGroup filterOn(String filterKey, String id) {
    return filterOn(filterKey, id, Filters.FilterOperator.eq);
  }

  private static Filters.FilterGroup filterOn(
      String filterKey, String id, Filters.FilterOperator operator) {
    return PaginationFixture.simpleSearchWithAndOperator(filterKey, id, operator).getFilterGroup();
  }

  private String uri(Form form, String suffix) {
    String base =
        form == Form.PREFIXED_A
            ? TENANT_PREFIX.replace("{tenantId}", tenantA) + "/fulltextsearch"
            : GLOBAL_SEARCH_URI;
    return base + suffix;
  }

  private ResultActions searchUsers(Form form, Filters.FilterGroup filter) throws Exception {
    SearchPaginationInput input =
        PaginationFixture.getDefault().textSearch(SEARCH_TERM).filterGroup(filter).size(50).build();
    return mvc.perform(
        post(uri(form, "/" + USER_CLASS))
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(input))
            .with(csrf()));
  }

  private ResultActions countAll(Form form) throws Exception {
    FullTextSearchApi.SearchTerm term = new FullTextSearchApi.SearchTerm();
    term.setSearchTerm(SEARCH_TERM);
    return mvc.perform(
        post(uri(form, ""))
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(term))
            .with(csrf()));
  }
}

package io.openaev.rest.search;

import static io.openaev.rest.search.FullTextSearchUserTestHelper.assertFoundExactly;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.filterOn;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.searchUsers;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.usersNamed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.rest.search.FullTextSearchUserTestHelper.LinkedUsers;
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
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The filters on the tags and the teams of a user match the tags and teams of the tenants where the
 * caller may search users, with every operator. Tenant A holds users u1 (a tag and a team of A), u3
 * (none) and u4 (a second tag and team of A); tenant B holds a tag and a team, linked to the user
 * u2 of A in the cases of another tenant.
 */
@Transactional
@TestInstance(PER_CLASS)
@WithMockUser
@DisplayName("Filters on the tags and teams of users, scoped to the tenants of the caller")
class FullTextSearchUserLinkFilterApiTest extends IntegrationTest {

  private static final String SEARCH_TERM = "quillwortlinkfilter";
  private static final Set<String> EVERY_USER = Set.of("u1", "u2", "u3", "u4");

  /** How the value of a filter is taken from the id of the linked row. */
  enum Value {
    NONE,
    ID,
    PREFIX,
    SUFFIX;

    String of(String id) {
      return switch (this) {
        case NONE -> null;
        case ID -> id;
        case PREFIX -> id.substring(0, 8);
        case SUFFIX -> id.substring(id.length() - 8);
      };
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private FullTextSearchUserTestHelper helper;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private Tenants tenants;
  private Map<String, User> users;
  private Map<String, String> linksOfU1;

  @BeforeEach
  void setUp() throws Exception {
    helper.reset();
    tenants = helper.createTenantsWithCallerInA("link-filter");
    LinkedUsers linked = helper.persistLinkedUsers(SEARCH_TERM, tenants.a());
    users = linked.byLabel();
    linksOfU1 =
        Map.of("user_tags", linked.tagOfU1().getId(), "user_teams", linked.teamOfU1().getId());
  }

  @Nested
  @DisplayName("Links held in another tenant only")
  class Rule {

    private Map<String, String> linksOfB;

    /** The user u2 of A, linked to a tag and a team of B only; the caller joins B. */
    @BeforeEach
    void setUpLinksOfB() {
      Tag tagOfB = helper.persistTag(tenants.b());
      User u2 = helper.persistUser(SEARCH_TERM, "u2", null, List.of(tagOfB), tenants.a());
      Team teamOfB = helper.persistTeam(tenants.b(), u2);
      users.put("u2", u2);
      linksOfB = Map.of("user_tags", tagOfB.getId(), "user_teams", teamOfB.getId());
      assertThat(helper.tagIdsOf(users.get("u1"), tenants.a()))
          .contains(linksOfU1.get("user_tags"));
      assertThat(helper.tagIdsOf(u2, tenants.a())).doesNotContain(linksOfU1.get("user_tags"));
      assertThat(helper.tagIdsOf(u2, tenants.b())).contains(tagOfB.getId());
      assertThat(helper.teamIdsOf(u2, tenants.b())).contains(teamOfB.getId());
      assertThat(helper.isMember(u2, tenants.a())).isTrue();
      tenantHelper.attachCurrentUserToTenant(tenants.b());
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rows")
    @DisplayName("given links held in another tenant only, should answer as for a user with none")
    void given_linksOfAnotherTenantOnly_should_answerAsForAUserWithNone(
        String key, FilterOperator operator, Value value, Set<String> expected) throws Exception {
      // Arrange
      String idOfB = Objects.requireNonNull(linksOfB.get(key));

      // Act
      ResultActions result =
          mvc.perform(searchUsers(SEARCH_TERM, filterOn(key, value.of(idOfB), operator)));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertFoundExactly(found, usersNamed(users, expected));
    }

    private static Stream<Arguments> rows() {
      return onTagsAndTeams(
          Arguments.of(FilterOperator.empty, Value.NONE, Set.of("u2", "u3")),
          Arguments.of(FilterOperator.not_empty, Value.NONE, Set.of("u1", "u4")),
          Arguments.of(FilterOperator.eq, Value.ID, Set.of()),
          Arguments.of(FilterOperator.not_eq, Value.ID, EVERY_USER),
          Arguments.of(FilterOperator.contains, Value.PREFIX, Set.of()),
          Arguments.of(FilterOperator.not_contains, Value.PREFIX, EVERY_USER));
    }
  }

  @Nested
  @DisplayName("Links held in the scope only")
  class Controls {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rows")
    @DisplayName("given links of the scope only, should answer with the users the operator selects")
    void given_linksOfTheScopeOnly_should_answerWithTheUsersTheOperatorSelects(
        String key, FilterOperator operator, Value value, Set<String> expected) throws Exception {
      // Arrange
      String idOfU1 = Objects.requireNonNull(linksOfU1.get(key));

      // Act
      ResultActions result =
          mvc.perform(searchUsers(SEARCH_TERM, filterOn(key, value.of(idOfU1), operator)));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertFoundExactly(found, usersNamed(users, expected));
    }

    /** What the operator selects among u1 (the linked row), u3 (none) and u4 (another row). */
    private static Stream<Arguments> rows() {
      return onTagsAndTeams(
          Arguments.of(FilterOperator.eq, Value.ID, Set.of("u1")),
          Arguments.of(FilterOperator.not_eq, Value.ID, Set.of("u3", "u4")),
          Arguments.of(FilterOperator.contains, Value.PREFIX, Set.of("u1")),
          Arguments.of(FilterOperator.not_contains, Value.PREFIX, Set.of("u3", "u4")),
          Arguments.of(FilterOperator.starts_with, Value.PREFIX, Set.of("u1")),
          Arguments.of(FilterOperator.not_starts_with, Value.PREFIX, Set.of("u4")),
          Arguments.of(FilterOperator.ends_with, Value.SUFFIX, Set.of("u1")),
          Arguments.of(FilterOperator.not_ends_with, Value.SUFFIX, Set.of("u4")),
          Arguments.of(FilterOperator.empty, Value.NONE, Set.of("u3")),
          Arguments.of(FilterOperator.not_empty, Value.NONE, Set.of("u1", "u4")));
    }
  }

  // -- HELPERS --

  /** Each row once on the tags and once on the teams, with the filter key first. */
  private static Stream<Arguments> onTagsAndTeams(Arguments... rows) {
    return Stream.of("user_tags", "user_teams")
        .flatMap(
            key ->
                Stream.of(rows)
                    .map(row -> Arguments.of(key, row.get()[0], row.get()[1], row.get()[2])));
  }
}

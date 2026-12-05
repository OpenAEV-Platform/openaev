package io.openaev.rest.search;

import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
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
 * The filters on the tags and the teams of a user match the tags and teams of the tenants where the
 * caller may search users, with every operator. Tenant A holds users u1 (a tag and a team of A), u3
 * (none) and u4 (a second tag and team of A); tenant B holds a tag and a team, linked to the user
 * u2 of A in the rule cases.
 */
@Transactional
@TestInstance(PER_CLASS)
@WithMockUser
@DisplayName("Filters on the tags and teams of users, scoped to the tenants of the caller")
class FullTextSearchUserLinkFilterApiTest extends IntegrationTest {

  private static final String SEARCH_TERM = "quillwortlinkfilter";
  private static final String USER_CLASS = User.class.getName();
  private static final Filters.FilterOperator[] OPERATORS = Filters.FilterOperator.values();

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EntityManager entityManager;
  @Autowired private UserComposer userComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private User u1;
  private User u3;
  private User u4;
  private User u2;
  private Tag tagOfU1;
  private Tag tagOfB;
  private Team teamOfU1;
  private Team teamOfB;

  @BeforeEach
  void setUp() throws Exception {
    userComposer.reset();
    tagComposer.reset();
    teamComposer.reset();
    tenantA = tenantHelper.createTenant("link-filter-a").getId();
    tenantB = tenantHelper.createTenant("link-filter-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    tenantHelper.grantCapabilitiesInTenant(
        tenantA, Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));

    tagOfU1 = persistTag(tenantA);
    Tag tagOfU4 = persistTag(tenantA);
    u1 = persistUser("u1", tagOfU1);
    u3 = persistUser("u3", null);
    u4 = persistUser("u4", tagOfU4);
    teamOfU1 = persistTeam(tenantA, u1);
    persistTeam(tenantA, u4);
  }

  /** The user u2 of A, linked to a tag and a team of B only. */
  private void addUserOfBLinks() {
    tagOfB = persistTag(tenantB);
    u2 = persistUser("u2", tagOfB);
    teamOfB = persistTeam(tenantB, u2);
    entityManager.flush();
    entityManager.clear();
    assertEquals(0, rows("users_tags", u2, "tag_id", tagOfU1.getId()));
    assertEquals(1, rows("users_tags", u2, "tag_id", tagOfB.getId()));
    assertEquals(1, rows("users_teams", u2, "team_id", teamOfB.getId()));
    assertEquals(1, rows("users_tenants", u2, "tenant_id", tenantA));
  }

  @Nested
  @DisplayName("RULE")
  class Rule {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rows")
    @DisplayName("given links held in another tenant only, should answer as for a user with none")
    void given_linksOfAnotherTenantOnly_should_answerAsForAUserWithNone(
        String key, Filters.FilterOperator operator, Set<String> expected) throws Exception {
      // Arrange
      addUserOfBLinks();
      tenantHelper.attachCurrentUserToTenant(tenantB);
      entityManager.flush();
      entityManager.clear();
      String idOfB = "user_tags".equals(key) ? tagOfB.getId() : teamOfB.getId();
      List<String> values = valuesFor(operator, idOfB);
      Set<String> ids = ids(expected);

      // Act
      ResultActions result = search(filterOn(key, operator, values));

      // Assert
      result.andExpect(status().isOk());
      result.andExpect(jsonPath("$.content[*].id", containsInAnyOrder(ids.toArray())));
      result.andExpect(jsonPath("$.totalElements").value(ids.size()));
    }

    private static Stream<Arguments> rows() {
      return Stream.of("user_tags", "user_teams")
          .flatMap(
              key ->
                  Stream.of(
                          Arguments.of(Filters.FilterOperator.empty, Set.of("u2", "u3")),
                          Arguments.of(Filters.FilterOperator.not_empty, Set.of("u1", "u4")),
                          Arguments.of(Filters.FilterOperator.eq, Set.<String>of()),
                          Arguments.of(
                              Filters.FilterOperator.not_eq, Set.of("u1", "u2", "u3", "u4")),
                          Arguments.of(Filters.FilterOperator.contains, Set.<String>of()),
                          Arguments.of(
                              Filters.FilterOperator.not_contains, Set.of("u1", "u2", "u3", "u4")))
                      .map(a -> Arguments.of(key, a.get()[0], a.get()[1])));
    }
  }

  @Nested
  @DisplayName("CONTROLS")
  class Controls {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rows")
    @DisplayName("given links of the scope only, should answer with the users the operator selects")
    void given_linksOfTheScopeOnly_should_answerWithTheUsersTheOperatorSelects(
        String key, Filters.FilterOperator operator, Set<String> expected) throws Exception {
      // Arrange
      String idOfU1 = "user_tags".equals(key) ? tagOfU1.getId() : teamOfU1.getId();
      List<String> values = valuesFor(operator, idOfU1);
      Set<String> ids = ids(expected);

      // Act
      ResultActions result = search(filterOn(key, operator, values));

      // Assert
      result.andExpect(status().isOk());
      result.andExpect(jsonPath("$.content[*].id", containsInAnyOrder(ids.toArray())));
      result.andExpect(jsonPath("$.totalElements").value(ids.size()));
    }

    /** What the operator selects among u1 (the linked row), u3 (none) and u4 (another row). */
    private static Stream<Arguments> rows() {
      Function<Filters.FilterOperator, Set<String>> selected =
          operator ->
              switch (operator) {
                case eq, contains, starts_with, ends_with -> Set.of("u1");
                case not_eq, not_contains -> Set.of("u3", "u4");
                case not_starts_with, not_ends_with -> Set.of("u4");
                case empty -> Set.of("u3");
                case not_empty -> Set.of("u1", "u4");
                default -> null;
              };
      return Stream.of("user_tags", "user_teams")
          .flatMap(
              key ->
                  Stream.of(OPERATORS)
                      .filter(operator -> selected.apply(operator) != null)
                      .map(operator -> Arguments.of(key, operator, selected.apply(operator))));
    }
  }

  @Nested
  @DisplayName("CONTROLS, shapes of the filter")
  class Shapes {

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    @DisplayName("given a shape of filter, should answer as the shared filter utilities do")
    void given_aShapeOfFilter_should_answerAsTheSharedFilterUtilitiesDo(
        String name, BiFunction<String, String, Filters.FilterGroup> group, Set<String> expected)
        throws Exception {
      // Arrange
      Filters.FilterGroup filterGroup = group.apply(tagOfU1.getId(), teamOfU1.getId());
      Set<String> ids = ids(expected);

      // Act
      ResultActions result = search(filterGroup);

      // Assert
      result.andExpect(status().isOk());
      result.andExpect(jsonPath("$.content[*].id", containsInAnyOrder(ids.toArray())));
      result.andExpect(jsonPath("$.totalElements").value(ids.size()));
    }

    private static Stream<Arguments> rows() {
      Set<String> all = Set.of("u1", "u3", "u4");
      Set<String> none = Set.of();
      Set<String> onlyU1 = Set.of("u1");
      return Stream.of(
          row("blank value, eq", all, tag(op(Filters.FilterOperator.eq, null, " "))),
          row("blank value, not_eq", all, tag(op(Filters.FilterOperator.not_eq, null, ""))),
          row("null value, eq", all, tag(op(Filters.FilterOperator.eq, null, (String) null))),
          row("no values, eq", all, tag(op(Filters.FilterOperator.eq, null))),
          row("null operator is eq", onlyU1, tag(op(null, null, "{id}"))),
          row(
              "or of values",
              onlyU1,
              tag(op(Filters.FilterOperator.eq, FilterMode.or, "x", "{id}"))),
          row(
              "and of values",
              none,
              tag(op(Filters.FilterOperator.eq, FilterMode.and, "x", "{id}"))),
          row("no mode is or", onlyU1, tag(op(Filters.FilterOperator.eq, null, "x", "{id}"))),
          row(
              "group in or mode",
              Set.of("u1", "u3"),
              (tagId, teamId) ->
                  group(
                      FilterMode.or,
                      filter("user_tags", op(Filters.FilterOperator.eq, null, tagId)),
                      filter("user_tags", op(Filters.FilterOperator.empty, null)))),
          row(
              "group in and mode with a filter that is not a link",
              onlyU1,
              (tagId, teamId) ->
                  group(
                      FilterMode.and,
                      filter("user_teams", op(Filters.FilterOperator.eq, null, teamId)),
                      filter("user_email", op(Filters.FilterOperator.contains, null, ".u1@")))),
          row("a null filter alone", all, (tagId, teamId) -> group(FilterMode.and, nullFilter())),
          row(
              "a null filter and a link filter, in and mode",
              onlyU1,
              (tagId, teamId) ->
                  group(
                      FilterMode.and,
                      nullFilter(),
                      filter("user_tags", op(Filters.FilterOperator.eq, null, tagId)))),
          row(
              "a null filter and a link filter, in or mode",
              all,
              (tagId, teamId) ->
                  group(
                      FilterMode.or,
                      nullFilter(),
                      filter("user_tags", op(Filters.FilterOperator.eq, null, tagId)))),
          row(
              "a null filter and a filter that is not a link",
              onlyU1,
              (tagId, teamId) ->
                  group(
                      FilterMode.and,
                      nullFilter(),
                      filter("user_email", op(Filters.FilterOperator.contains, null, ".u1@")))),
          row("empty filter list", all, (tagId, teamId) -> group(FilterMode.and)),
          row(
              "no filter list",
              all,
              (tagId, teamId) -> {
                Filters.FilterGroup noList = group(FilterMode.and);
                noList.setFilters(null);
                return noList;
              }));
    }
  }

  // -- FIXTURES --

  private Tag persistTag(String tenantId) {
    return tagComposer
        .forTag(TagFixture.getTagWithText("link-" + UUID.randomUUID()))
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  private User persistUser(String label, Tag tag) {
    UserComposer.Composer composer =
        userComposer.forUser(
            UserFixture.getUser("Link", label, SEARCH_TERM + "." + label + "@example.com"));
    if (tag != null) {
      composer.withTag(tagComposer.forTag(tag));
    }
    User user = composer.persist().get();
    tenantHelper.attachUserToTenant(user.getId(), tenantA);
    return user;
  }

  private Team persistTeam(String tenantId, User member) {
    Team team = TeamFixture.getTeam(member, "link-" + UUID.randomUUID(), false);
    return teamComposer.forTeam(team).withTenant(new Tenant(tenantId)).persist().get();
  }

  // -- HELPERS --

  /** The ids of the users named by their label. */
  private Set<String> ids(Set<String> labels) {
    return labels.stream()
        .map(
            label ->
                switch (label) {
                  case "u1" -> u1.getId();
                  case "u2" -> u2.getId();
                  case "u3" -> u3.getId();
                  default -> u4.getId();
                })
        .collect(java.util.stream.Collectors.toSet());
  }

  /** The value an operator is sent with: none, the id, a prefix, or a suffix of the id. */
  private static List<String> valuesFor(Filters.FilterOperator operator, String id) {
    return switch (operator) {
      case empty, not_empty -> List.of();
      case contains, not_contains, starts_with, not_starts_with -> List.of(id.substring(0, 8));
      case ends_with, not_ends_with -> List.of(id.substring(id.length() - 8));
      default -> List.of(id);
    };
  }

  // -- SHAPES --

  private static final class Op {
    private final Filters.FilterOperator operator;
    private final FilterMode mode;
    private final List<String> values;

    private Op(Filters.FilterOperator operator, FilterMode mode, List<String> values) {
      this.operator = operator;
      this.mode = mode;
      this.values = values;
    }
  }

  private static Op op(Filters.FilterOperator operator, FilterMode mode, String... values) {
    return new Op(operator, mode, values.length == 0 ? null : Arrays.asList(values));
  }

  private static Filters.Filter filter(String key, Op op) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey(key);
    filter.setOperator(op.operator);
    filter.setMode(op.mode);
    filter.setValues(op.values);
    return filter;
  }

  private static Filters.Filter nullFilter() {
    return null;
  }

  private static Filters.FilterGroup group(FilterMode mode, Filters.Filter... filters) {
    Filters.FilterGroup group = Filters.FilterGroup.filterGroupWithFilters(Arrays.asList(filters));
    group.setMode(mode);
    return group;
  }

  /** A filter on the tags of a user whose value "{id}" stands for the tag of u1. */
  private static BiFunction<String, String, Filters.FilterGroup> tag(Op op) {
    return (tagId, teamId) ->
        group(
            FilterMode.and,
            filter(
                "user_tags",
                new Op(
                    op.operator,
                    op.mode,
                    op.values == null
                        ? null
                        : op.values.stream().map(v -> "{id}".equals(v) ? tagId : v).toList())));
  }

  private static Arguments row(
      String name, Set<String> expected, BiFunction<String, String, Filters.FilterGroup> group) {
    return Arguments.of(name, group, expected);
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

  private static Filters.FilterGroup filterOn(
      String key, Filters.FilterOperator operator, List<String> values) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey(key);
    filter.setValues(values);
    filter.setOperator(operator);
    return Filters.FilterGroup.filterGroupWithFilters(List.of(filter));
  }

  private ResultActions search(Filters.FilterGroup filter) throws Exception {
    SearchPaginationInput input =
        PaginationFixture.getDefault().textSearch(SEARCH_TERM).filterGroup(filter).size(50).build();
    return mvc.perform(
        post(GLOBAL_SEARCH_URI + "/" + USER_CLASS)
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(input))
            .with(csrf()));
  }
}

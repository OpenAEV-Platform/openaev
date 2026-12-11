package io.openaev.rest.search;

import static io.openaev.rest.search.FullTextSearchUserTestHelper.assertFoundExactly;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.searchUsers;
import static io.openaev.rest.search.FullTextSearchUserTestHelper.usersNamed;
import static io.openaev.utils.fixtures.FilterFixture.getFilter;
import static io.openaev.utils.fixtures.FilterFixture.getFilterGroup;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.rest.search.FullTextSearchUserTestHelper.LinkedUsers;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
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
 * A filter group on the tags and the teams of a user answers, in each of its shapes, as the shared
 * filter utilities answer for any other filter. Tenant A holds users u1 (a tag and a team of A), u3
 * (none) and u4 (a second tag and team of A).
 */
@Transactional
@TestInstance(PER_CLASS)
@WithMockUser
@DisplayName("Shapes of the filters on the tags and teams of users")
class FullTextSearchUserLinkFilterShapesApiTest extends IntegrationTest {

  private static final String SEARCH_TERM = "quillwortlinkshapes";

  @Autowired private MockMvc mvc;
  @Autowired private FullTextSearchUserTestHelper helper;

  private LinkedUsers linked;

  @BeforeEach
  void setUp() throws Exception {
    helper.reset();
    String tenantA = helper.createTenantsWithCallerInA("link-shapes").a();
    linked = helper.persistLinkedUsers(SEARCH_TERM, tenantA);
  }

  @Nested
  @DisplayName("Filter groups on the links of the scope")
  class Shapes {

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    @DisplayName("given a shape of filter, should answer as the shared filter utilities do")
    void given_aShapeOfFilter_should_answerAsTheSharedFilterUtilitiesDo(
        String name, BiFunction<String, String, Filters.FilterGroup> group, Set<String> expected)
        throws Exception {
      // Arrange
      Filters.FilterGroup filterGroup =
          group.apply(linked.tagOfU1().getId(), linked.teamOfU1().getId());

      // Act
      ResultActions result = mvc.perform(searchUsers(SEARCH_TERM, filterGroup));

      // Assert
      String found =
          result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertFoundExactly(found, usersNamed(linked.byLabel(), expected));
    }

    /** The name of the shape, the group built from the ids of the tag and team of u1, the users. */
    private static Stream<Arguments> rows() {
      Set<String> all = Set.of("u1", "u3", "u4");
      Set<String> onlyU1 = Set.of("u1");
      Filters.Filter nullFilter = null;
      return Stream.of(
          row("blank value, eq", all, (tag, team) -> onTags(FilterOperator.eq, null, List.of(" "))),
          row(
              "blank value, not_eq",
              all,
              (tag, team) -> onTags(FilterOperator.not_eq, null, List.of(""))),
          row(
              "null value, eq",
              all,
              (tag, team) -> onTags(FilterOperator.eq, null, Arrays.asList((String) null))),
          row("no values, eq", all, (tag, team) -> onTags(FilterOperator.eq, null, null)),
          row("null operator is eq", onlyU1, (tag, team) -> onTags(null, null, List.of(tag))),
          row(
              "or of values",
              onlyU1,
              (tag, team) -> onTags(FilterOperator.eq, FilterMode.or, List.of("x", tag))),
          row(
              "and of values",
              Set.of(),
              (tag, team) -> onTags(FilterOperator.eq, FilterMode.and, List.of("x", tag))),
          row(
              "no mode is or",
              onlyU1,
              (tag, team) -> onTags(FilterOperator.eq, null, List.of("x", tag))),
          row(
              "group in or mode",
              Set.of("u1", "u3"),
              (tag, team) ->
                  getFilterGroup(
                      FilterMode.or,
                      List.of(
                          getFilter("user_tags", FilterOperator.eq, null, List.of(tag)),
                          getFilter("user_tags", FilterOperator.empty, null, null)))),
          row(
              "group in and mode with a filter that is not a link",
              onlyU1,
              (tag, team) ->
                  getFilterGroup(
                      FilterMode.and,
                      List.of(
                          getFilter("user_teams", FilterOperator.eq, null, List.of(team)),
                          getFilter(
                              "user_email", FilterOperator.contains, null, List.of(".u1@"))))),
          row(
              "a null filter alone",
              all,
              (tag, team) -> getFilterGroup(FilterMode.and, Arrays.asList(nullFilter))),
          row(
              "a null filter and a link filter, in and mode",
              onlyU1,
              (tag, team) ->
                  getFilterGroup(
                      FilterMode.and,
                      Arrays.asList(
                          nullFilter,
                          getFilter("user_tags", FilterOperator.eq, null, List.of(tag))))),
          row(
              "a null filter and a link filter, in or mode",
              all,
              (tag, team) ->
                  getFilterGroup(
                      FilterMode.or,
                      Arrays.asList(
                          nullFilter,
                          getFilter("user_tags", FilterOperator.eq, null, List.of(tag))))),
          row(
              "a null filter and a filter that is not a link",
              onlyU1,
              (tag, team) ->
                  getFilterGroup(
                      FilterMode.and,
                      Arrays.asList(
                          nullFilter,
                          getFilter(
                              "user_email", FilterOperator.contains, null, List.of(".u1@"))))),
          row("empty filter list", all, (tag, team) -> getFilterGroup(FilterMode.and, List.of())),
          row("no filter list", all, (tag, team) -> getFilterGroup(FilterMode.and, null)));
    }
  }

  // -- HELPERS --

  /** A group in {@code and} mode of one filter on the tags of a user. */
  private static Filters.FilterGroup onTags(
      FilterOperator operator, FilterMode mode, List<String> values) {
    return getFilterGroup(FilterMode.and, List.of(getFilter("user_tags", operator, mode, values)));
  }

  private static Arguments row(
      String name, Set<String> expected, BiFunction<String, String, Filters.FilterGroup> group) {
    return Arguments.of(name, group, expected);
  }
}

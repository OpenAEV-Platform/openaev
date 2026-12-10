package io.openaev.rest.search;

import static io.openaev.search.FullTextSearchApi.GLOBAL_SEARCH_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Base;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.search.FullTextSearchApi;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.OrganizationComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Fixtures, reads and requests shared by the tests of the full text search of users: users of a
 * tenant with their tags and teams, read back through the repositories in the scope of the tenant
 * that owns the row.
 */
@Component
@RequiredArgsConstructor
public class FullTextSearchUserTestHelper {

  static final String USER_CLASS = User.class.getName();

  private final EntityManager entityManager;
  private final TenantScopedTransaction tenantTx;
  private final TenantRepository tenantRepository;
  private final UserRepository userRepository;
  private final UserComposer userComposer;
  private final TagComposer tagComposer;
  private final TeamComposer teamComposer;
  private final OrganizationComposer organizationComposer;
  private final TenantIsolationTestHelper tenantHelper;

  /** The tenants A and B of a test. */
  record Tenants(String a, String b) {}

  /**
   * The users u1 (a tag and a team of the tenant), u3 (none) and u4 (another tag and team), keyed
   * by label in a map a test may extend.
   */
  record LinkedUsers(Map<String, User> byLabel, Tag tagOfU1, Team teamOfU1) {}

  void reset() {
    userComposer.reset();
    tagComposer.reset();
    teamComposer.reset();
    organizationComposer.reset();
  }

  // -- FIXTURES --

  /** Tenants A and B; the current user is a member of A only, with the users capability there. */
  Tenants createTenantsWithCallerInA(String name) throws DependenciesManagerException {
    String tenantA = tenantHelper.createTenant(name + "-a").getId();
    String tenantB = tenantHelper.createTenant(name + "-b").getId();
    tenantHelper.detachCurrentUserFromTenant(tenantB);
    tenantHelper.grantCapabilitiesInTenant(
        tenantA, Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES));
    return new Tenants(tenantA, tenantB);
  }

  LinkedUsers persistLinkedUsers(String searchTerm, String tenantId) {
    Tag tagOfU1 = persistTag(tenantId);
    Tag tagOfU4 = persistTag(tenantId);
    User u1 = persistUser(searchTerm, "u1", null, List.of(tagOfU1), tenantId);
    User u3 = persistUser(searchTerm, "u3", null, List.of(), tenantId);
    User u4 = persistUser(searchTerm, "u4", null, List.of(tagOfU4), tenantId);
    Team teamOfU1 = persistTeam(tenantId, u1);
    persistTeam(tenantId, u4);
    return new LinkedUsers(new HashMap<>(Map.of("u1", u1, "u3", u3, "u4", u4)), tagOfU1, teamOfU1);
  }

  Tag persistTag(String tenantId) {
    return tagComposer
        .forTag(TagFixture.getTagWithText("search-" + UUID.randomUUID()))
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  Organization persistOrganization(String tenantId) {
    return organizationComposer
        .forOrganization(OrganizationFixture.createOrganization())
        .withTenant(new Tenant(tenantId))
        .persist()
        .get();
  }

  /** A team of the tenant whose only member is {@code member}. */
  Team persistTeam(String tenantId, User member) {
    Team team = TeamFixture.getTeam(member, "search-" + UUID.randomUUID(), false);
    return teamComposer.forTeam(team).withTenant(new Tenant(tenantId)).persist().get();
  }

  /**
   * A user whose e-mail starts with {@code searchTerm}, member of {@code tenantIds}.
   *
   * @param organization the organization of the user, or null for none
   */
  User persistUser(
      String searchTerm,
      String label,
      Organization organization,
      Collection<Tag> tags,
      String... tenantIds) {
    UserComposer.Composer composer =
        userComposer.forUser(
            UserFixture.getUser("Search", label, searchTerm + "." + label + "@example.com"));
    if (organization != null) {
      composer.withOrganization(organization);
    }
    tags.forEach(tag -> composer.withTag(tagComposer.forTag(tag)));
    User user = composer.persist().get();
    for (String tenantId : tenantIds) {
      tenantHelper.attachUserToTenant(user.getId(), tenantId);
    }
    return user;
  }

  // -- READS --

  boolean isMember(User user, String tenantId) {
    return read(tenantId, () -> tenantRepository.existsByUserIdAndTenantId(user.getId(), tenantId));
  }

  /** The ids of the tags of {@code user} that belong to {@code tenantId}. */
  Set<String> tagIdsOf(User user, String tenantId) {
    return read(tenantId, () -> idsOf(loadUser(user).getTags()));
  }

  /** The ids of the teams of {@code user} that belong to {@code tenantId}. */
  Set<String> teamIdsOf(User user, String tenantId) {
    return read(tenantId, () -> idsOf(loadUser(user).getTeams()));
  }

  /**
   * Runs {@code work} in the scope of {@code tenantId}, on a session flushed and cleared before and
   * cleared after, so no entity loaded in that scope serves a later request.
   */
  private <T> T read(String tenantId, Supplier<T> work) {
    entityManager.flush();
    entityManager.clear();
    T result = tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenantId), work::get);
    entityManager.clear();
    return result;
  }

  private User loadUser(User user) {
    return userRepository.findById(user.getId()).orElseThrow();
  }

  private static Set<String> idsOf(Collection<? extends Base> rows) {
    return rows.stream().map(Base::getId).collect(Collectors.toSet());
  }

  // -- REQUESTS --

  /** The search of users on {@code searchUri}: the plain route or a tenant route. */
  static MockHttpServletRequestBuilder searchUsers(
      String searchUri, String searchTerm, Filters.FilterGroup filterGroup) {
    SearchPaginationInput input =
        PaginationFixture.getDefault()
            .textSearch(searchTerm)
            .filterGroup(filterGroup)
            .size(50)
            .build();
    return post(searchUri + "/" + USER_CLASS)
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(input))
        .with(csrf());
  }

  static MockHttpServletRequestBuilder searchUsers(
      String searchTerm, Filters.FilterGroup filterGroup) {
    return searchUsers(GLOBAL_SEARCH_URI, searchTerm, filterGroup);
  }

  /** The counts of results of every searchable class on {@code searchUri}. */
  static MockHttpServletRequestBuilder countAll(String searchUri, String searchTerm) {
    FullTextSearchApi.SearchTerm term = new FullTextSearchApi.SearchTerm();
    term.setSearchTerm(searchTerm);
    return post(searchUri)
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(term))
        .with(csrf());
  }

  /** A group of one filter on {@code filterKey}, with the value {@code value} or none when null. */
  static Filters.FilterGroup filterOn(
      String filterKey, String value, Filters.FilterOperator operator) {
    return PaginationFixture.simpleSearchWithAndOperator(filterKey, value, operator)
        .getFilterGroup();
  }

  /** The users of {@code byLabel} named by {@code labels}; every label must name one. */
  static List<User> usersNamed(Map<String, User> byLabel, Collection<String> labels) {
    return labels.stream().map(label -> Objects.requireNonNull(byLabel.get(label), label)).toList();
  }

  // -- ASSERTIONS --

  /** The page of {@code body} holds exactly {@code users}, and its total counts them. */
  static void assertFoundExactly(String body, Collection<User> users) {
    List<String> ids = users.stream().map(User::getId).toList();
    assertThatJson(body)
        .inPath("$.content[*].id")
        .isArray()
        .containsExactlyInAnyOrderElementsOf(ids);
    assertThatJson(body).inPath("$.totalElements").isEqualTo(ids.size());
  }
}

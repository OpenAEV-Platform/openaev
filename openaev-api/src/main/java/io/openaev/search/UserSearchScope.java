package io.openaev.search;

import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;

import io.openaev.database.model.Base;
import io.openaev.database.model.Filters;
import io.openaev.database.model.User;
import io.openaev.database.specification.UserSpecification;
import jakarta.persistence.criteria.Join;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import org.springframework.data.jpa.domain.Specification;

/**
 * Users belong to the tenants they are a member of. The organizations, tags and teams of a user
 * that a search filters on or answers with are those of the tenants where the caller may search
 * users.
 */
final class UserSearchScope implements SearchScope<User> {

  /** The filters of a user that name rows of another table, with the collection they range over. */
  private static final Map<String, String> LINK_FILTERS =
      Map.of("user_tags", "tags", "user_teams", "teams");

  @Override
  public Specification<User> filterByTenant(String tenantId) {
    return UserSpecification.inTenants(List.of(tenantId));
  }

  /**
   * The filters on the tags and the teams of a user match only the rows of {@code tenantIds}; every
   * other filter is computed by the shared filter utilities. The conditions on the organizations
   * and tags joins come after the filters, which open the organizations join; the result query
   * opens the tags join before it applies this specification.
   *
   * @param filterGroup the filters of the search, or null for none
   * @param tenantIds the tenants of the request scope where the caller may search users
   * @return the specification of the filter group, with the joins restricted to {@code tenantIds}
   */
  @Override
  public Specification<User> computeFilterGroup(
      @Nullable Filters.FilterGroup filterGroup, List<String> tenantIds) {
    return computeFilters(filterGroup, tenantIds)
        .and(UserSpecification.organizationsInTenants(tenantIds))
        .and(UserSpecification.tagsInTenants(tenantIds));
  }

  private static Specification<User> computeFilters(
      @Nullable Filters.FilterGroup filterGroup, List<String> tenantIds) {
    if (Filters.isEmptyFilterGroup(filterGroup)) {
      return computeFilterGroupJpa(filterGroup);
    }
    List<Specification<User>> specifications =
        filterGroup.getFilters().stream().map(filter -> computeFilter(filter, tenantIds)).toList();
    return Filters.FilterMode.or.equals(filterGroup.getMode())
        ? Specification.anyOf(specifications)
        : Specification.allOf(specifications);
  }

  private static Specification<User> computeFilter(
      @Nullable Filters.Filter filter, List<String> tenantIds) {
    if (filter != null && LINK_FILTERS.containsKey(filter.getKey())) {
      return UserSpecification.linkFilterInTenants(
          tenantIds,
          filter,
          LINK_FILTERS.get(filter.getKey()),
          UserSearchScope::computeSharedFilter);
    }
    return computeSharedFilter(filter, new HashMap<>());
  }

  /** A null filter matches every user, as in a filter group of the shared filter utilities. */
  private static Specification<User> computeSharedFilter(
      @Nullable Filters.Filter filter, Map<String, Join<Base, Base>> joins) {
    return computeFilterGroupJpa(
        new Filters.FilterGroup(Filters.FilterMode.and, Collections.singletonList(filter)), joins);
  }
}

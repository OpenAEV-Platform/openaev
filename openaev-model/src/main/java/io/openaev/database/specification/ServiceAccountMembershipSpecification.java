package io.openaev.database.specification;

import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterGroup;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.ServiceAccountMembership;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/**
 * The "Service accounts" filter of the groups and roles lists, platform and tenant: "With a service
 * account" or "Without", on the current membership. It is not a column, so the generic filter
 * engine does not know it: the service takes it out of the filter group with {@link #extract}
 * before the generic engine runs, then applies the specifications of {@link ServiceAccountFilters}.
 */
public final class ServiceAccountMembershipSpecification {

  private static final String FILTER_KEY = "service_accounts";

  private ServiceAccountMembershipSpecification() {}

  /**
   * Removes the service-accounts filters from the group, which keeps the other filters.
   *
   * @return the removed filters with the mode of the group
   */
  public static ServiceAccountFilters extract(FilterGroup filterGroup) {
    if (filterGroup == null || filterGroup.getFilters() == null) {
      return new ServiceAccountFilters(List.of(), FilterMode.and);
    }
    List<Filter> membership =
        filterGroup.getFilters().stream().filter(f -> FILTER_KEY.equals(f.getKey())).toList();
    filterGroup.setFilters(
        new ArrayList<>(
            filterGroup.getFilters().stream()
                .filter(f -> !FILTER_KEY.equals(f.getKey()))
                .toList()));
    return new ServiceAccountFilters(membership, filterGroup.getMode());
  }

  /** The removed filters of one request, and the mode that combines them. */
  public record ServiceAccountFilters(List<Filter> filters, FilterMode mode) {

    /** Groups that contain at least one service account, as the filter asks. */
    public Specification<Group> onGroups() {
      return combine(
          (root, query, cb) -> {
            Subquery<Integer> sub = query.subquery(Integer.class);
            Root<Group> group = sub.from(Group.class);
            Join<Group, User> member = group.join("users");
            sub.select(cb.literal(1))
                .where(
                    cb.equal(group.get("id"), root.get("id")),
                    cb.equal(member.get("type"), UserType.SERVICE));
            return cb.exists(sub);
          });
    }

    /** Roles with at least one group that contains a service account, as the filter asks. */
    public Specification<Role> onRoles() {
      return combine(
          (root, query, cb) -> {
            Subquery<Integer> sub = query.subquery(Integer.class);
            Root<Group> group = sub.from(Group.class);
            Join<Group, Role> role = group.join("roles");
            Join<Group, User> member = group.join("users");
            sub.select(cb.literal(1))
                .where(
                    cb.equal(role.get("id"), root.get("id")),
                    cb.equal(member.get("type"), UserType.SERVICE));
            return cb.exists(sub);
          });
    }

    private <T> Specification<T> combine(Membership<T> membership) {
      return (root, query, cb) -> {
        List<Predicate> predicates = new ArrayList<>();
        for (Filter filter : filters) {
          Predicate predicate = predicateOf(filter, root, query, cb, membership);
          if (predicate != null) {
            predicates.add(predicate);
          }
        }
        if (predicates.isEmpty()) {
          return cb.conjunction();
        }
        return mode == FilterMode.or
            ? cb.or(predicates.toArray(Predicate[]::new))
            : cb.and(predicates.toArray(Predicate[]::new));
      };
    }

    private static <T> Predicate predicateOf(
        Filter filter,
        Root<T> root,
        CriteriaQuery<?> query,
        CriteriaBuilder cb,
        Membership<T> membership) {
      if (filter.getValues() == null || filter.getValues().isEmpty()) {
        return null;
      }
      boolean negated = filter.getOperator() == FilterOperator.not_eq;
      List<Predicate> values = new ArrayList<>();
      for (String value : filter.getValues()) {
        if (ServiceAccountMembership.WITH.name().equals(value)) {
          values.add(
              negated
                  ? cb.not(membership.exists(root, query, cb))
                  : membership.exists(root, query, cb));
        } else if (ServiceAccountMembership.WITHOUT.name().equals(value)) {
          values.add(
              negated
                  ? membership.exists(root, query, cb)
                  : cb.not(membership.exists(root, query, cb)));
        }
      }
      if (values.isEmpty()) {
        return null;
      }
      // Same as the generic engine: a negative filter means "none of these values", whatever the
      // mode.
      return negated || filter.getMode() == FilterMode.and
          ? cb.and(values.toArray(Predicate[]::new))
          : cb.or(values.toArray(Predicate[]::new));
    }

    @FunctionalInterface
    private interface Membership<T> {
      Predicate exists(Root<T> root, CriteriaQuery<?> query, CriteriaBuilder cb);
    }
  }
}

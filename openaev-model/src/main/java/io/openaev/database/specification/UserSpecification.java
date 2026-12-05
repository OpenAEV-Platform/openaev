package io.openaev.database.specification;

import io.openaev.database.model.Base;
import io.openaev.database.model.Filters;
import io.openaev.database.model.User;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.springframework.data.jpa.domain.Specification;

public class UserSpecification {

  private UserSpecification() {}

  /** Filters users by a single ID. */
  public static Specification<User> byId(@NotBlank final String id) {
    return (root, query, cb) -> cb.equal(root.get("id"), id);
  }

  /** Filters users whose ID is in the given list. */
  public static Specification<User> fromIds(@NotNull final List<String> ids) {
    return (root, query, cb) -> root.get("id").in(ids);
  }

  /**
   * Restricts to the given tenant every join of the user on {@code organizations} that has no
   * condition yet, such as the one a generic {@code user_organization} filter creates. A user holds
   * one organization per tenant, so without it a filter would also match the organizations the user
   * holds in the other tenants of the caller.
   *
   * <p>It adds no predicate: it must be composed <em>after</em> the specification that creates the
   * join, in the result query and in the count query.
   */
  public static Specification<User> organizationsInTenant(@NotBlank final String tenantId) {
    return (root, query, cb) -> {
      root.getJoins().stream()
          .filter(join -> "organizations".equals(join.getAttribute().getName()))
          .filter(join -> join.getOn() == null)
          .forEach(join -> join.on(cb.equal(join.get("tenant").get("id"), tenantId)));
      return null;
    };
  }

  /** Filters users that belong to the given tenant via the {@code users_tenants} join table. */
  public static Specification<User> inTenant(@NotBlank final String tenantId) {
    return (root, query, cb) -> cb.equal(root.join("tenants").get("id"), tenantId);
  }

  /**
   * Filters users that are a member of any of the given tenants, with an {@code exists} subquery so
   * the membership never multiplies the outer row (which would repeat a user, and fan out its
   * aggregated tags, once per in-scope tenant).
   */
  public static Specification<User> inTenants(@NotNull final Collection<String> tenantIds) {
    return (root, query, cb) -> {
      jakarta.persistence.criteria.Subquery<Integer> membership = query.subquery(Integer.class);
      jakarta.persistence.criteria.Root<User> member = membership.from(User.class);
      jakarta.persistence.criteria.Join<Object, Object> tenant = member.join("tenants");
      membership
          .select(cb.literal(1))
          .where(cb.equal(member.get("id"), root.get("id")), tenant.get("id").in(tenantIds));
      return cb.exists(membership);
    };
  }

  /**
   * Scopes the organizations join a filter opened (filtering players by organization) to the given
   * tenants, so an organization filter only matches organizations within the caller's tenants,
   * never an organization of another tenant held by the same (platform-level) user. Applied after
   * the filter specification, which is what opens the join. Same mechanism as {@link
   * #organizationsInTenant} for a set of tenants.
   */
  public static Specification<User> organizationsInTenants(
      @NotNull final Collection<String> tenantIds) {
    return (root, query, cb) -> {
      root.getJoins().stream()
          .filter(join -> "organizations".equals(join.getAttribute().getName()))
          .filter(join -> join.getOn() == null)
          .forEach(join -> join.on(join.get("tenant").get("id").in(tenantIds)));
      return null;
    };
  }

  /**
   * Restricts to the given tenants the tags join of a result row, which the query opens before the
   * specification runs. Filter subqueries are not joins of the root and are outside it. Same
   * mechanism as {@link #organizationsInTenants}.
   */
  public static Specification<User> tagsInTenants(@NotNull final Collection<String> tenantIds) {
    return (root, query, cb) -> {
      root.getJoins().stream()
          .filter(join -> "tags".equals(join.getAttribute().getName()))
          .filter(join -> join.getOn() == null)
          .forEach(join -> join.on(join.get("tenant").get("id").in(tenantIds)));
      return null;
    };
  }

  /**
   * A filter on a link of a user to rows of another table, matching only the linked rows of {@code
   * tenantIds}: the answer is the one for a user that has no other link. The operators on a
   * collection of ids are subqueries, one per value; the others apply to a join of the link
   * restricted to the tenants, computed by {@code onJoin} (the shared filter utilities, which this
   * module does not depend on) from the filter and the joins it may reuse.
   *
   * @param tenantIds the tenants whose linked rows match; never empty for a caller who may search
   * @param relation the collection of the user the filter ranges over ({@code tags}, {@code teams})
   */
  public static Specification<User> linkFilterInTenants(
      @NotNull final Collection<String> tenantIds,
      @NotNull final Filters.Filter filter,
      @NotBlank final String relation,
      @NotNull
          final BiFunction<Filters.Filter, Map<String, Join<Base, Base>>, Specification<User>>
              onJoin) {
    Filters.FilterOperator operator =
        filter.getOperator() == null ? Filters.FilterOperator.eq : filter.getOperator();
    List<String> values = filter.getValues() == null ? List.of() : filter.getValues();
    boolean orOfValues = !Filters.FilterMode.and.equals(filter.getMode());
    return switch (operator) {
      case eq, contains ->
          (root, query, cb) -> {
            Predicate[] predicates =
                values.stream()
                    .map(
                        value ->
                            linkExists(
                                root, query, cb, relation, tenantIds, operator, value, false))
                    .toArray(Predicate[]::new);
            return predicates.length == 0
                ? cb.conjunction()
                : orOfValues ? cb.or(predicates) : cb.and(predicates);
          };
      case not_eq, not_contains ->
          (root, query, cb) -> {
            Filters.FilterOperator positive =
                operator == Filters.FilterOperator.not_eq
                    ? Filters.FilterOperator.eq
                    : Filters.FilterOperator.contains;
            return cb.and(
                values.stream()
                    .map(
                        value ->
                            linkExists(root, query, cb, relation, tenantIds, positive, value, true))
                    .toArray(Predicate[]::new));
          };
      default ->
          (root, query, cb) -> {
            Join<Base, Base> join = root.join(relation, JoinType.LEFT);
            join.on(join.get("tenant").get("id").in(tenantIds));
            Map<String, Join<Base, Base>> joins = new HashMap<>();
            joins.put(relation, join);
            return onJoin.apply(filter, joins).toPredicate(root, query, cb);
          };
    };
  }

  /**
   * The linked row of {@code root} in the tenants whose id equals or contains {@code value}, or
   * none of them when {@code negate}. A blank value selects every user.
   */
  private static Predicate linkExists(
      Root<User> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String relation,
      Collection<String> tenantIds,
      Filters.FilterOperator operator,
      String value,
      boolean negate) {
    if (value == null || value.isBlank()) {
      return cb.conjunction();
    }
    Subquery<Integer> subquery = query.subquery(Integer.class);
    Join<User, Base> join = subquery.correlate(root).join(relation);
    Expression<String> id = cb.lower(join.get("id").as(String.class));
    String text = value.toLowerCase();
    Predicate matching =
        operator == Filters.FilterOperator.eq
            ? cb.equal(id, text)
            : cb.like(id, "%" + escapeLike(text) + "%", LIKE_ESCAPE);
    subquery.select(cb.literal(1)).where(matching, join.get("tenant").get("id").in(tenantIds));
    return negate ? cb.not(cb.exists(subquery)) : cb.exists(subquery);
  }

  private static final char LIKE_ESCAPE = '\\';

  /** User text must match literally: "_" and "%" are LIKE wildcards. */
  private static String escapeLike(String text) {
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}

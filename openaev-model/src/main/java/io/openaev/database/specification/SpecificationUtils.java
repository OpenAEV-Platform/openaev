package io.openaev.database.specification;

import io.openaev.database.model.*;
import jakarta.annotation.Nullable;
import jakarta.persistence.criteria.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/**
 * Utility class providing reusable Spring Data JPA Specification builders.
 *
 * <p>This class contains static methods for constructing JPA Specifications used in dynamic
 * queries. It provides:
 *
 * <ul>
 *   <li>Full-text search capabilities using PostgreSQL text search functions
 *   <li>Grant-based access control filtering for RBAC
 *   <li>Subquery builders for complex authorization checks
 *   <li>Common filtering patterns (e.g., ID in list)
 * </ul>
 *
 * <p>The specifications can be composed using {@code .and()} and {@code .or()} operators to build
 * complex query conditions.
 *
 * @see Specification
 * @see GrantableBase
 */
public class SpecificationUtils {

  private SpecificationUtils() {
    // Utility class - prevent instantiation
  }

  /**
   * Full Text Search with several properties instead of just one
   *
   * @param searchTerm the search term
   * @param properties the properties to check
   */
  public static <T extends Base> Specification<T> fullTextSearch(
      @NotBlank final String searchTerm, @NotBlank final List<String> properties) {
    return (root, query, cb) -> {
      List<Predicate> listOfPredicates = new ArrayList<>();
      for (String property : properties) {
        Expression<Double> tsVector =
            cb.function("to_tsvector", Double.class, cb.literal("simple"), root.get(property));
        Expression<Double> tsQuery =
            cb.function("to_tsquery", Double.class, cb.literal("simple"), cb.literal(searchTerm));
        Expression<Double> rank = cb.function("ts_rank", Double.class, tsVector, tsQuery);
        query.orderBy(cb.desc(rank));
        listOfPredicates.add(cb.greaterThan(rank, 0.01));
      }

      return cb.or(listOfPredicates.toArray(new Predicate[0]));
    };
  }

  /**
   * Specification to filter entities based on user grants. Usage:
   * myResourceSearchSpecification.and(SpecificationUtils.hasGrantAccess(grantsFilterName, userId,
   * isAdmin)) Only works for entities that have the @Grantable annotation, return cb.conjunction()
   * otherwise.
   *
   * @param userId ID of the user performing the search
   * @param isAdminOrBypass true id the user performing the search has admin privileges
   * @param hasCapaForClass true id the user has the capa for the specific class to bypass grants
   * @param grantType the minimum grant type required to access the resource
   */
  public static <T extends Base> Specification<T> hasGrantAccess(
      final String userId,
      final boolean isAdminOrBypass,
      boolean hasCapaForClass,
      Grant.GRANT_TYPE grantType) {
    return hasGrantAccess(userId, isAdminOrBypass, hasCapaForClass, grantType, null);
  }

  /**
   * Same as above, for the rows of one tenant: only grants held through a group of that tenant or
   * through a platform group count, as a grant applies in the tenant of the group that holds it.
   *
   * @param tenantId the tenant of the rows, or null for grants held through a group of any tenant
   */
  public static <T extends Base> Specification<T> hasGrantAccess(
      final String userId,
      final boolean isAdminOrBypass,
      boolean hasCapaForClass,
      Grant.GRANT_TYPE grantType,
      @Nullable final String tenantId) {
    return (root, query, cb) -> {
      Class<?> entityClass = root.getJavaType();

      // If the user is an admin or there is no grant system associated with T
      if (isAdminOrBypass
          || !GrantableBase.class.isAssignableFrom(entityClass)
          || hasCapaForClass) {
        return cb.conjunction(); // Always true
      }

      List<Grant.GRANT_TYPE> allowedGrantTypes = grantType.andHigher();
      Grant.GRANT_RESOURCE_TYPE resourceType = GrantableBase.getGrantResourceType(entityClass);

      // If this entity is an Inject (atomic testing), grants can target:
      //  - the inject itself (atomic testing id)
      //  - OR the linked scenario id
      //  - OR the linked exercise/simulation id
      //
      // So expand the set of resource types we accept in the grant subquery.
      List<Grant.GRANT_RESOURCE_TYPE> resourceTypes = new ArrayList<>();
      if (resourceType == Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING) {
        // add the atomic-type itself
        resourceTypes.add(resourceType);
        // add parent-level resource types that can also grant access
        // adjust names if your model uses SIMULATION vs EXERCISE naming
        resourceTypes.add(Grant.GRANT_RESOURCE_TYPE.SCENARIO);
        resourceTypes.add(Grant.GRANT_RESOURCE_TYPE.SIMULATION);
      } else {
        resourceTypes.add(resourceType);
      }

      // Add grant filtering
      // Create subquery to find all resource IDs the user can access
      Subquery<String> accessibleResources = query.subquery(String.class);
      // We'll query from grants table
      Root<Grant> grantTable = accessibleResources.from(Grant.class);
      // Join to groups table (Grant has a 'group' field of type Group)
      Join<Grant, Group> groupTable = grantTable.join("group");
      // Join to users (Group has a 'users' collection)
      Join<Group, User> userTable = groupTable.join("users");
      // Join to the resource table (Grant class has a '{resource}' field of type ResourceType)
      accessibleResources.select(grantTable.get("resourceId"));
      // WHERE the user in the join matches our userId AND grant name is of the given value
      List<Predicate> conditions = new ArrayList<>();
      conditions.add(cb.equal(userTable.get("id"), userId));
      conditions.add(grantTable.get("grantResourceType").in(resourceTypes));
      conditions.add(grantTable.get("name").in(allowedGrantTypes));
      if (tenantId != null) {
        conditions.add(groupCountsInTenant(cb, groupTable, cb.literal(tenantId)));
      }
      accessibleResources.where(cb.and(conditions.toArray(new Predicate[0])));

      // Special handling for Inject: check its own id OR its scenario.id OR its exercise.id
      if (Inject.class.isAssignableFrom(entityClass)) {
        Predicate byInjectId = root.get("id").in(accessibleResources);
        Predicate byScenarioId = root.get("scenario").get("id").in(accessibleResources);
        Predicate byExerciseId = root.get("exercise").get("id").in(accessibleResources);
        return cb.or(byInjectId, byScenarioId, byExerciseId);
      }

      // Default: entity id must be in accessible resources
      return root.get("id").in(accessibleResources);
    };
  }

  /**
   * Creates a subquery that returns all resource IDs of a specific type that the user has access to
   * through grants. Can be used to get injects belonging to a scenario or simulation where the user
   * is granted, for example.
   *
   * @param query The parent criteria query used to create the subquery
   * @param cb The criteria builder for constructing query predicates
   * @param userId The ID of the user whose accessible resources are being queried
   * @param tenantId The tenant the grants must count in: only grants held through a group of that
   *     tenant or through a platform group are considered
   * @param resourceType The type of resource to filter by (e.g., "SCENARIO", "EXERCISE")
   * @param allowedGrantTypes List of grant types that provide access (e.g., OBSERVER and higher)
   * @return A subquery that selects resource IDs the user can access
   */
  public static Subquery<String> accessibleResourcesSubquery(
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String userId,
      String tenantId,
      Grant.GRANT_RESOURCE_TYPE resourceType,
      List<Grant.GRANT_TYPE> allowedGrantTypes) {
    return accessibleResourcesSubquery(
        query, cb, userId, cb.literal(tenantId), resourceType, allowedGrantTypes);
  }

  /**
   * Same as above, for a tenant that is an expression: a literal, or a column of the outer query. A
   * column makes the subquery correlated, so the database runs it once per row of the outer query;
   * a resource whose rows are many and whose tenant is a column reads its grants through {@link
   * #accessibleResourcesSubquery(CriteriaQuery, CriteriaBuilder, String, GrantGroups,
   * Grant.GRANT_RESOURCE_TYPE, List)} instead.
   *
   * @param rowTenant the tenant the grant must count for
   */
  public static Subquery<String> accessibleResourcesSubquery(
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String userId,
      Expression<String> rowTenant,
      Grant.GRANT_RESOURCE_TYPE resourceType,
      List<Grant.GRANT_TYPE> allowedGrantTypes) {

    Subquery<String> accessibleResources = query.subquery(String.class);
    Root<Grant> grantTable = accessibleResources.from(Grant.class);
    Join<Grant, Group> groupTable = grantTable.join("group");
    Join<Group, User> userTable = groupTable.join("users");

    // Select resourceId directly since we're not joining to the resource table
    accessibleResources.select(grantTable.get("resourceId"));

    // WHERE user matches AND the group counts in the tenant AND resourceType matches AND grant
    // type is allowed
    accessibleResources.where(
        cb.and(
            cb.equal(userTable.get("id"), userId),
            groupCountsInTenant(cb, groupTable, rowTenant),
            cb.equal(grantTable.get("grantResourceType"), resourceType),
            grantTable.get("name").in(allowedGrantTypes)));

    return accessibleResources;
  }

  /** The groups a grant is held through, for the grants of a resource whose tenant is a column. */
  public enum GrantGroups {
    /** The grants held through a group with no tenant: they count in every tenant. */
    PLATFORM,
    /**
     * The grants held through a group of a tenant, keyed by {@link SpecificationUtils#tenantKey}.
     */
    KEYED_BY_TENANT
  }

  /**
   * The grants of the user, in one of two sets that do not depend on the row they are matched with,
   * so the database evaluates each once per statement:
   *
   * <ul>
   *   <li>{@link GrantGroups#PLATFORM}: the resource ids of the grants held through a platform
   *       group; a resource matches in any tenant;
   *   <li>{@link GrantGroups#KEYED_BY_TENANT}: the keys {@link SpecificationUtils#tenantKey} builds
   *       from the resource id and the tenant of the group that holds the grant; a resource matches
   *       in a tenant when the key built from the resource and that tenant is in the set.
   * </ul>
   *
   * A resource id repeats across tenants, so a grant counts for a row of a tenant when its group
   * belongs to that tenant or is a platform group: {@code id IN platform OR key(id, rowTenant) IN
   * keyedByTenant}.
   *
   * @param query The parent criteria query used to create the subquery
   * @param cb The criteria builder for constructing query predicates
   * @param userId The ID of the user whose grants are read
   * @param groups The set to build: the platform groups' resource ids or the tenant groups' keys
   * @param resourceType The type of resource to filter by
   * @param allowedGrantTypes List of grant types that provide access (e.g., OBSERVER and higher)
   * @return A subquery that selects resource ids, or tenant keys
   */
  public static Subquery<String> accessibleResourcesSubquery(
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String userId,
      GrantGroups groups,
      Grant.GRANT_RESOURCE_TYPE resourceType,
      List<Grant.GRANT_TYPE> allowedGrantTypes) {

    Subquery<String> accessibleResources = query.subquery(String.class);
    Root<Grant> grantTable = accessibleResources.from(Grant.class);
    Join<Grant, Group> groupTable = grantTable.join("group");
    Join<Group, User> userTable = groupTable.join("users");

    List<Predicate> conditions = new ArrayList<>();
    conditions.add(cb.equal(userTable.get("id"), userId));
    conditions.add(cb.equal(grantTable.get("grantResourceType"), resourceType));
    conditions.add(grantTable.get("name").in(allowedGrantTypes));
    if (groups == GrantGroups.PLATFORM) {
      accessibleResources.select(grantTable.get("resourceId"));
      conditions.add(groupCountsInTenant(cb, groupTable));
    } else {
      accessibleResources.select(groupTenantKey(cb, grantTable, groupTable));
    }
    accessibleResources.where(cb.and(conditions.toArray(new Predicate[0])));

    return accessibleResources;
  }

  /**
   * A grant applies in the tenant of the group that holds it, and in every tenant when that group
   * is a platform group.
   */
  private static Predicate groupCountsInTenant(
      CriteriaBuilder cb, Join<Grant, Group> groupTable, Expression<String> tenantId) {
    return cb.or(
        cb.isNull(groupTable.get("tenant")),
        cb.equal(groupTable.get("tenant").get("id"), tenantId));
  }

  /** A grant held through a platform group counts in every tenant: the group has no tenant. */
  private static Predicate groupCountsInTenant(CriteriaBuilder cb, Join<Grant, Group> groupTable) {
    return cb.isNull(groupTable.get("tenant"));
  }

  /**
   * The key of a grant held through a group of a tenant: the resource id and the tenant of the
   * group. The key carries the group's tenant, so a grant matches only a row of that tenant; a
   * platform group gives a null key, which matches nothing.
   */
  private static Expression<String> groupTenantKey(
      CriteriaBuilder cb, Root<Grant> grantTable, Join<Grant, Group> groupTable) {
    return tenantKey(
        cb, grantTable.<String>get("resourceId"), groupTable.get("tenant").<String>get("id"));
  }

  /**
   * The key of a resource in a tenant, {@code resource|tenant}, built with the SQL concatenation so
   * a null resource gives a null key. A tenant id is a 36-character UUID and ends the key, so two
   * keys are equal exactly when the resources are equal and the tenants are equal.
   */
  public static Expression<String> tenantKey(
      CriteriaBuilder cb, Expression<String> resourceId, Expression<String> tenantId) {
    return cb.concat(cb.concat(resourceId, "|"), tenantId);
  }

  public static <T extends GrantableBase>
      BiFunction<Specification<T>, Pageable, Page<T>> withGrantFilter(
          JpaSpecificationExecutor<T> repo,
          Grant.GRANT_TYPE grantType,
          String userId,
          boolean isAdminOrBypass,
          boolean hasCapaForClass) {
    return (spec, pageable) -> {
      Specification<T> grantSpec =
          SpecificationUtils.hasGrantAccess(userId, isAdminOrBypass, hasCapaForClass, grantType);
      return repo.findAll(spec == null ? grantSpec : spec.and(grantSpec), pageable);
    };
  }

  public static <T extends Base> Specification<T> hasIdIn(List<String> ids) {
    return (root, query, cb) -> root.get("id").in(ids);
  }
}

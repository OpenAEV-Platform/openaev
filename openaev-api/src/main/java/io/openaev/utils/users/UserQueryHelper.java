package io.openaev.utils.users;

import static io.openaev.api.users.dto.UserOutput.*;
import static io.openaev.utils.JpaUtils.arrayAggOnField;
import static io.openaev.utils.JpaUtils.arrayAggOnId;
import static io.openaev.utils.JpaUtils.createLeftJoin;

import io.openaev.api.users.dto.UserOutput;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;

public class UserQueryHelper {

  private UserQueryHelper() {}

  // -- SELECT --

  private static final String QUERY_ALIAS_TENANT_NAMES = "query_tenant_names";

  /**
   * Selects users with the organization they hold in the given tenant (tenant-scoped APIs): the
   * tenant the request works on, which the request may name in {@code X-Tenant-Ids}.
   */
  public static void select(
      CriteriaBuilder cb, CriteriaQuery<Tuple> cq, Root<User> userRoot, String tenantId) {
    select(cb, cq, userRoot, tenantId, false);
  }

  /** Selects users without any organization: organizations are tenant-level (platform APIs). */
  public static void selectForPlatform(
      CriteriaBuilder cb, CriteriaQuery<Tuple> cq, Root<User> userRoot) {
    select(cb, cq, userRoot, null, true);
  }

  private static void select(
      CriteriaBuilder cb,
      CriteriaQuery<Tuple> cq,
      Root<User> userRoot,
      String tenantId,
      boolean platform) {
    // Joins
    Join<User, ?> tagJoin = createLeftJoin(userRoot, "tags");
    Join<User, Tenant> tenantJoin = createLeftJoin(userRoot, "tenants");

    // Array aggregations
    HibernateCriteriaBuilder hcb = (HibernateCriteriaBuilder) cb;
    Expression<String[]> tagIdsExpression = arrayAggOnId(hcb, tagJoin);
    Expression<String[]> tenantIdsExpression = arrayAggOnId(hcb, tenantJoin);
    Expression<String[]> tenantNamesExpression = arrayAggOnField(hcb, tenantJoin, "name");

    if (platform) {
      cq.multiselect(
          userRoot.get("id").alias(ALIAS_ID),
          userRoot.get("email").alias(ALIAS_EMAIL),
          userRoot.get("firstname").alias(ALIAS_FIRSTNAME),
          userRoot.get("lastname").alias(ALIAS_LASTNAME),
          userRoot.get("password").alias("user_password"),
          userRoot.get("pgpKey").alias(ALIAS_PGP_KEY),
          userRoot.get("phone").alias(ALIAS_PHONE),
          userRoot.get("phone2").alias(ALIAS_PHONE2),
          cb.nullLiteral(String.class).alias(ALIAS_ORGANIZATION_ID),
          cb.nullLiteral(String.class).alias(ALIAS_ORGANIZATION_NAME),
          tagIdsExpression.alias(ALIAS_TAGS),
          userRoot.get("admin").alias(ALIAS_ADMIN),
          userRoot.get("type").alias(ALIAS_TYPE),
          userRoot.get("ssoManaged").alias(ALIAS_SSO_MANAGED),
          tenantIdsExpression.alias(ALIAS_TENANTS),
          tenantNamesExpression.alias(QUERY_ALIAS_TENANT_NAMES));
      cq.groupBy(userRoot.get("id"));
      return;
    }

    // A user holds one organization per tenant: the join is restricted to the given tenant, or a
    // user of several tenants would be returned once per organization.
    Join<User, Organization> organizationJoin = userRoot.join("organizations", JoinType.LEFT);
    organizationJoin.on(cb.equal(organizationJoin.get("tenant").get("id"), tenantId));

    cq.multiselect(
        userRoot.get("id").alias(ALIAS_ID),
        userRoot.get("email").alias(ALIAS_EMAIL),
        userRoot.get("firstname").alias(ALIAS_FIRSTNAME),
        userRoot.get("lastname").alias(ALIAS_LASTNAME),
        userRoot.get("password").alias("user_password"),
        userRoot.get("pgpKey").alias(ALIAS_PGP_KEY),
        userRoot.get("phone").alias(ALIAS_PHONE),
        userRoot.get("phone2").alias(ALIAS_PHONE2),
        organizationJoin.get("id").alias(ALIAS_ORGANIZATION_ID),
        organizationJoin.get("name").alias(ALIAS_ORGANIZATION_NAME),
        tagIdsExpression.alias(ALIAS_TAGS),
        userRoot.get("admin").alias(ALIAS_ADMIN),
        userRoot.get("type").alias(ALIAS_TYPE),
        userRoot.get("ssoManaged").alias(ALIAS_SSO_MANAGED),
        tenantIdsExpression.alias(ALIAS_TENANTS),
        tenantNamesExpression.alias(QUERY_ALIAS_TENANT_NAMES));

    // organizations is tenant-active: the inspector wraps the joined table in a sub-query, so
    // PostgreSQL can no longer infer organization_name from organization_id - list it explicitly.
    cq.groupBy(userRoot.get("id"), organizationJoin.get("id"), organizationJoin.get("name"));
  }

  // -- EXECUTION --

  /** Executes query without tenant info (for tenant-scoped APIs). */
  public static List<UserOutput> execution(TypedQuery<Tuple> query) {
    return execution(query, false);
  }

  /** Executes query with tenant info (for platform-scoped APIs). */
  public static List<UserOutput> executionWithTenants(TypedQuery<Tuple> query) {
    return execution(query, true);
  }

  private static List<UserOutput> execution(TypedQuery<Tuple> query, boolean includeTenants) {
    return query.getResultList().stream()
        .map(
            tuple -> {
              String pgpKey = tuple.get(ALIAS_PGP_KEY, String.class);
              Set<String> tagIds =
                  Arrays.stream(tuple.get(ALIAS_TAGS, String[].class)).collect(Collectors.toSet());
              List<UserOutput.UserTenantOutput> tenants = null;
              if (includeTenants) {
                String[] tenantIds = tuple.get(ALIAS_TENANTS, String[].class);
                String[] tenantNames = tuple.get(QUERY_ALIAS_TENANT_NAMES, String[].class);
                tenants =
                    IntStream.range(0, tenantIds.length)
                        .mapToObj(
                            i ->
                                new UserOutput.UserTenantOutput(
                                    tenantIds[i], i < tenantNames.length ? tenantNames[i] : null))
                        .distinct()
                        .toList();
              }
              return UserOutput.builder()
                  .id(tuple.get(ALIAS_ID, String.class))
                  .email(tuple.get(ALIAS_EMAIL, String.class))
                  .firstname(tuple.get(ALIAS_FIRSTNAME, String.class))
                  .lastname(tuple.get(ALIAS_LASTNAME, String.class))
                  .pgpKey(pgpKey)
                  .phone(tuple.get(ALIAS_PHONE, String.class))
                  .phone2(tuple.get(ALIAS_PHONE2, String.class))
                  .organizationId(tuple.get(ALIAS_ORGANIZATION_ID, String.class))
                  .organizationName(tuple.get(ALIAS_ORGANIZATION_NAME, String.class))
                  .tags(tagIds)
                  .admin(tuple.get(ALIAS_ADMIN, Boolean.class))
                  .type(tuple.get(ALIAS_TYPE, UserType.class))
                  .ssoManaged(tuple.get(ALIAS_SSO_MANAGED, Boolean.class))
                  .tenants(tenants)
                  .build();
            })
        .toList();
  }
}

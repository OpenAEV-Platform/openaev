package io.openaev.database.specification;

import io.openaev.database.model.*;
import io.openaev.database.model.payload.PayloadIdentity;
import jakarta.annotation.Nullable;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

public class InjectorContractSpecification {

  private InjectorContractSpecification() {}

  public static Specification<InjectorContract> fromAttackPattern(String attackPatternId) {
    return (root, query, cb) -> cb.equal(root.get("attackPatterns").get("id"), attackPatternId);
  }

  /** The contracts linked to the injector, compared on its key (id and tenant). */
  public static Specification<InjectorContract> fromInjector(Injector injector) {
    return (root, query, cb) -> cb.equal(root.join("injectorLinks").get("injector"), injector);
  }

  public static Specification<InjectorContract> byPayloadId(final String payloadId) {
    if (payloadId == null || payloadId.isEmpty()) {
      throw new IllegalArgumentException("Payload ID must not be null or empty");
    }
    return (root, query, cb) -> {
      Join<Object, Object> payload = root.join("payload", JoinType.LEFT);
      return cb.equal(payload.get("id"), payloadId);
    };
  }

  /**
   * Keeps one copy of each contract id: the best-ranked copy among those that match {@code
   * matching}. A built-in contract id repeats in every tenant that registers its injector, so a
   * scope of several tenants reads the same id once per tenant; with this specification a search,
   * its total and its facet counts read it once.
   *
   * <p>The ranking is the one of the contract GET with no selector, {@link CopyRanking}: the
   * default tenant's copy when the scope holds it, else the copy of the lowest tenant id. The other
   * copies are looked up through the same scope, so a scope of one tenant keeps every row. A copy
   * that {@code matching} refuses never outranks one it accepts: the contract is listed through the
   * best copy that satisfies the request's filter and text search.
   *
   * @param matching the filter and text search of the request and, where the caller applies one,
   *     its visibility predicate, applied to the competing copies; null when the request has none
   */
  public static Specification<InjectorContract> onePerContractId(
      @Nullable final Specification<InjectorContract> matching) {
    return (root, query, cb) -> {
      Subquery<Integer> betterCopy = query.subquery(Integer.class);
      Root<InjectorContract> other = betterCopy.from(InjectorContract.class);
      Path<String> otherTenant = other.get("compositeId").<String>get("tenantId");
      Path<String> rootTenant = root.get("compositeId").<String>get("tenantId");
      Predicate outranks =
          cb.and(
              cb.notEqual(otherTenant, rootTenant),
              cb.or(
                  cb.equal(otherTenant, Tenant.DEFAULT_TENANT_UUID),
                  cb.and(
                      cb.notEqual(rootTenant, Tenant.DEFAULT_TENANT_UUID),
                      cb.lessThan(otherTenant, rootTenant))));
      Predicate otherMatches = matching == null ? null : matching.toPredicate(other, query, cb);
      Predicate sameId =
          cb.equal(other.get("compositeId").get("id"), root.get("compositeId").get("id"));
      betterCopy
          .select(cb.literal(1))
          .where(
              otherMatches == null
                  ? cb.and(sameId, outranks)
                  : cb.and(sameId, outranks, otherMatches));
      return cb.not(cb.exists(betterCopy));
    };
  }

  /** Contracts without payload, and the version shown of each payload (none set: a local one). */
  public static Specification<InjectorContract> withLatestInstalledPayload() {
    return (root, query, cb) -> {
      Join<InjectorContract, Payload> payload = root.join("payload", JoinType.LEFT);
      Join<Payload, PayloadIdentity> identity = payload.join("identity", JoinType.LEFT);
      return cb.or(
          cb.isNull(payload.get("id")),
          cb.and(cb.isNull(identity.get("repository")), cb.isNull(identity.get("latestVersion"))),
          cb.equal(identity.get("latestVersion"), payload));
    };
  }

  // -- APPROVAL --

  /**
   * Only the contracts a user may pick for an inject: payload-less built-in actions and actions
   * whose payload version is approved.
   */
  public static Specification<InjectorContract> withApprovedOrNoPayload() {
    return (root, query, cb) -> {
      Join<Object, Object> payload = root.join("payload", JoinType.LEFT);
      return cb.or(
          cb.isNull(payload.get("id")),
          cb.equal(payload.get("approvalStatus"), Payload.PAYLOAD_APPROVAL_STATUS.APPROVED));
    };
  }

  /**
   * Contracts without payload, or whose payload is the newest approved, non-revoked version of an
   * installed one (payload approval): what pickers and automatic selection offer while a newer
   * version waits.
   */
  public static Specification<InjectorContract> withLatestApprovedPayload() {
    return (root, query, cb) -> {
      Join<InjectorContract, Payload> payload = root.join("payload", JoinType.LEFT);
      Join<Payload, PayloadIdentity> identity = payload.join("identity", JoinType.LEFT);
      Subquery<Integer> newerApproved = query.subquery(Integer.class);
      Root<Payload> other = newerApproved.from(Payload.class);
      newerApproved
          .select(cb.literal(1))
          .where(
              cb.equal(other.get("identity"), identity),
              cb.equal(other.get("approvalStatus"), Payload.PAYLOAD_APPROVAL_STATUS.APPROVED),
              cb.isFalse(other.get("revoked")),
              cb.greaterThan(other.<Instant>get("createdAt"), payload.<Instant>get("createdAt")));
      return cb.or(
          cb.isNull(payload.get("id")),
          cb.and(
              cb.equal(payload.get("approvalStatus"), Payload.PAYLOAD_APPROVAL_STATUS.APPROVED),
              cb.isFalse(payload.get("revoked")),
              cb.or(
                  cb.isNull(identity.get("repository")),
                  cb.isNotNull(identity.get("latestVersion"))),
              cb.not(cb.exists(newerApproved))));
    };
  }

  /**
   * Payload drafts, in views saved while Draft was a value of the Approval filter: contracts whose
   * payload version has one of {@code statuses}, or whose payload has a draft. With no status, only
   * the ones with a draft.
   */
  public static Specification<InjectorContract> withApprovalStatusOrDraft(
      Collection<Payload.PAYLOAD_APPROVAL_STATUS> statuses) {
    return (root, query, cb) -> {
      Join<Object, Object> payload = root.join("payload", JoinType.LEFT);
      Predicate hasDraft = cb.exists(draftOf(query, cb, payload));
      return statuses.isEmpty()
          ? hasDraft
          : cb.or(payload.get("approvalStatus").in(statuses), hasDraft);
    };
  }

  /**
   * Payload drafts (Threat Arsenal Status filter): contracts whose payload has one of {@code
   * statuses}, or whose payload has a draft. With no status, only the ones with a draft.
   */
  public static Specification<InjectorContract> withPayloadStatusOrDraft(
      Collection<Payload.PAYLOAD_STATUS> statuses) {
    return (root, query, cb) -> {
      Join<Object, Object> payload = root.join("payload", JoinType.LEFT);
      Predicate hasDraft = cb.exists(draftOf(query, cb, payload));
      return statuses.isEmpty() ? hasDraft : cb.or(payload.get("status").in(statuses), hasDraft);
    };
  }

  /** Contracts whose payload has a draft (the Draft count of the Status facet). */
  public static Specification<InjectorContract> withPayloadDraft() {
    return withApprovalStatusOrDraft(List.of());
  }

  private static Subquery<Integer> draftOf(
      CriteriaQuery<?> query, CriteriaBuilder cb, Join<Object, Object> payload) {
    Subquery<Integer> draft = query.subquery(Integer.class);
    Root<PayloadDraft> root = draft.from(PayloadDraft.class);
    return draft
        .select(cb.literal(1))
        .where(cb.equal(root.get("identity"), payload.get("identity")));
  }

  /**
   * Specification to filter InjectorContracts on the caller's rights in the tenant of each row. A
   * contract id repeats across tenants, so a copy is visible on rights held in its own tenant:
   *
   * <ul>
   *   <li>a platform administrator sees every row of the scope;
   *   <li>a role of a group of the row's tenant holds {@code ACCESS_THREAT_ARSENALS} or {@code
   *       BYPASS} (a platform group does not count);
   *   <li>a THREAT_ARSENAL grant of at least OBSERVER on the contract id or on its payload
   *       identity, held through a group of the row's tenant or a platform group.
   * </ul>
   *
   * @param currentUser current user performing the search
   * @return Specification for filtering InjectorContracts based on the caller's rights
   */
  public static Specification<InjectorContract> hasAccessToInjectorContract(
      final User currentUser) {
    return (root, query, cb) -> {
      if (currentUser.isAdmin()) {
        return cb.conjunction();
      }

      Path<String> rowTenant = root.get("compositeId").<String>get("tenantId");

      Subquery<Integer> holdsCapability = query.subquery(Integer.class);
      Root<Group> group = holdsCapability.from(Group.class);
      Join<Group, User> member = group.join("users");
      Join<Group, Role> role = group.join("roles");
      Join<Role, Capability> capability = role.join("capabilities");
      holdsCapability
          .select(cb.literal(1))
          .where(
              cb.equal(member.get("id"), currentUser.getId()),
              cb.equal(group.get("tenant").get("id"), rowTenant),
              capability.in(Capability.ACCESS_THREAT_ARSENALS, Capability.BYPASS));

      List<Grant.GRANT_TYPE> grantTypes = Grant.GRANT_TYPE.OBSERVER.andHigher();
      Subquery<String> platformGrants =
          SpecificationUtils.accessibleResourcesSubquery(
              query,
              cb,
              currentUser.getId(),
              SpecificationUtils.GrantGroups.PLATFORM,
              Grant.GRANT_RESOURCE_TYPE.THREAT_ARSENAL,
              grantTypes);
      Subquery<String> tenantGrants =
          SpecificationUtils.accessibleResourcesSubquery(
              query,
              cb,
              currentUser.getId(),
              SpecificationUtils.GrantGroups.KEYED_BY_TENANT,
              Grant.GRANT_RESOURCE_TYPE.THREAT_ARSENAL,
              grantTypes);
      Path<String> contractId = root.get("compositeId").get("id");
      Path<String> payloadIdentity = root.join("payload", JoinType.LEFT).get("identity").get("id");
      return cb.or(
          cb.exists(holdsCapability),
          contractId.in(platformGrants),
          SpecificationUtils.tenantKey(cb, contractId, rowTenant).in(tenantGrants),
          payloadIdentity.in(platformGrants),
          SpecificationUtils.tenantKey(cb, payloadIdentity, rowTenant).in(tenantGrants));
    };
  }
}

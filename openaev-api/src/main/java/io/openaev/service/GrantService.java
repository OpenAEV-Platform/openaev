package io.openaev.service;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Grant.GRANT_RESOURCE_TYPE;
import io.openaev.database.model.Grant.GRANT_TYPE;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.database.repository.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class GrantService {

  private final GrantRepository grantRepository;
  private final ExerciseRepository exerciseRepository;
  private final ScenarioRepository scenarioRepository;
  private final InjectRepository injectRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final TenantScopedTransaction tenantTx;

  public boolean hasReadGrant(@NotBlank final String resourceId, @NotNull final User user) {
    return hasGrant(resourceId, user, GRANT_TYPE.OBSERVER);
  }

  /**
   * Same check as {@link #hasReadGrant(String, User)}, resolved in an explicit tenant: for a route
   * that carries no tenant of its own (the player routes), the grant is read in the tenant of the
   * resource, where the group that holds it lives.
   *
   * @param tenantId the tenant whose groups, next to platform groups, count for the grant
   */
  public boolean hasReadGrantInTenant(
      @NotBlank final String resourceId,
      @NotNull final User user,
      @NotBlank final String tenantId) {
    return hasGrant(resourceId, user, tenantId, GRANT_TYPE.OBSERVER);
  }

  public boolean hasWriteGrant(@NotBlank final String resourceId, @NotNull final User user) {
    return hasGrant(resourceId, user, GRANT_TYPE.PLANNER);
  }

  public boolean hasLaunchGrant(@NotBlank final String resourceId, @NotNull final User user) {
    return hasGrant(resourceId, user, GRANT_TYPE.LAUNCHER);
  }

  /**
   * Lists every grantable resource id the user can at least read (OBSERVER grant or higher),
   * regardless of the resource type. Used to filter listings of entities that reference grantable
   * resources by id (e.g. reporting templates built around a scenario or simulation).
   *
   * @param user the user whose grants are resolved
   * @return the distinct resource ids the user holds a read grant on
   */
  public List<String> findReadGrantedResourceIds(@NotNull final User user) {
    return this.grantRepository.resourceIdsByUserIdAndNameIn(
        user.getId(), GRANT_TYPE.OBSERVER.andHigher());
  }

  /**
   * Whether {@code user} holds {@code grantType} or higher on {@code resourceId}, through a group
   * that counts in {@link User#scopedTenantId()}: that tenant's own group, or a platform group.
   * Read with the transaction narrowed to that one tenant for the query alone, so a grant held
   * through a group of that tenant is visible even when the request's own scope is another tenant:
   * the query's own tenant parameter and the scope it runs under then always agree. Outside a
   * transaction there is no scope to narrow; every caller of this method runs inside one.
   *
   * <p>A user with no view, like a view of platform rights only, has no tenant: the grants count
   * through a platform group alone, and the transaction is not narrowed to any tenant.
   */
  private boolean hasGrant(
      @NotBlank final String resourceId,
      @NotNull final User user,
      @NotNull final GRANT_TYPE grantType) {
    String tenantId = user.scopedTenantId();
    if (tenantId == null) {
      return hasPlatformGrant(resourceId, user, grantType);
    }
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantId), () -> hasGrant(resourceId, user, tenantId, grantType));
  }

  private boolean hasGrant(
      @NotBlank final String resourceId,
      @NotNull final User user,
      @NotBlank final String tenantId,
      @NotNull final GRANT_TYPE grantType) {
    return this.grantRepository.existsByUserIdAndGroupTenantAndResourceIdAndNameIn(
        user.getId(), tenantId, resourceId, grantType.andHigher());
  }

  /**
   * The grant lookup of a view of platform rights, which holds no tenant: only a platform group
   * counts. Platform group rows carry no tenant, so a scope that names no tenant reads them.
   */
  private boolean hasPlatformGrant(
      @NotBlank final String resourceId,
      @NotNull final User user,
      @NotNull final GRANT_TYPE grantType) {
    return this.grantRepository.existsByUserIdAndGroupTenantAndResourceIdAndNameIn(
        user.getId(), null, resourceId, grantType.andHigher());
  }

  /**
   * Validates that the resource ID is not blank and names an existing resource of the declared
   * grant resource type, so a grant can never point at a resource of another type (a scenario id
   * declared as a simulation grant, for instance) or at a type that is not granted through a group.
   *
   * @param resourceId the resource ID to validate
   * @param resourceType the declared grant resource type
   * @param tenantId the tenant of the group the grant is for: a built-in contract id repeats across
   *     tenants, so a contract only counts when it exists in that one
   * @throws IllegalArgumentException if the resource ID is blank, the type is not grantable through
   *     a group, or no resource of that type has this ID
   */
  public void validateResourceIdForGrant(
      String resourceId, GRANT_RESOURCE_TYPE resourceType, String tenantId) {
    if (StringUtils.isBlank(resourceId)) {
      throw new IllegalArgumentException("A valid resource ID should be present");
    }
    if (resourceType == null) {
      throw new IllegalArgumentException("A valid resource type should be present");
    }

    boolean exists =
        switch (resourceType) {
          case SCENARIO -> scenarioRepository.existsById(resourceId);
          case SIMULATION -> exerciseRepository.existsById(resourceId);
          case ATOMIC_TESTING ->
              injectRepository.existsByIdAndScenarioIsNullAndExerciseIsNull(resourceId);
          // Threat arsenal: on the payload identity, else on the injector contract ID.
          case THREAT_ARSENAL ->
              injectorContractRepository.existsByPayloadIdentityIdAndTenant(resourceId, tenantId)
                  || injectorContractRepository.existsByContractIdAndTenant(resourceId, tenantId);
          default -> false;
        };

    if (!exists) {
      throw new IllegalArgumentException(
          "A valid resource ID of type " + resourceType + " should be present");
    }
  }

  /**
   * Ids a THREAT_ARSENAL grant on this contract may target: the contract id and the payload
   * identity of the contract's copy in the tenant of the request's scope. A contract id repeats
   * across tenants, so a scope of several tenants names no single copy: it takes the contract id
   * alone, and the handler refuses the request for want of one tenant.
   *
   * @param scopeTenants the tenants the request reads from
   */
  public List<String> threatArsenalGrantResources(
      @NotBlank final String contractId, @NotNull final Set<String> scopeTenants) {
    if (scopeTenants.size() != 1) {
      return List.of(contractId);
    }
    return injectorContractRepository
        .findByContractIdAndTenant(contractId, scopeTenants.iterator().next())
        .map(contract -> List.of(contractId, contract.getGrantResourceId()))
        .orElse(List.of(contractId))
        .stream()
        .distinct()
        .toList();
  }

  // -- CRUD --

  public Grant createGrant(
      @NotNull GRANT_TYPE name,
      Group group,
      @NotBlank String resourceId,
      @NotNull GRANT_RESOURCE_TYPE resourceType) {
    return grantRepository.save(Grant.of(name, group, resourceId, resourceType));
  }

  /** The grants of a resource, given again on another one (a new payload version's contract). */
  public List<Grant> copyGrants(
      @NotBlank String sourceResourceId,
      @NotBlank String targetResourceId,
      @NotNull GRANT_RESOURCE_TYPE resourceType) {
    return duplicateGrants(
        grantRepository.findAllByResourceIdAndGrantResourceType(sourceResourceId, resourceType),
        targetResourceId,
        resourceType);
  }

  public List<Grant> duplicateGrants(
      @NotNull List<Grant> sourceGrants,
      @NotBlank String targetResourceId,
      @NotNull GRANT_RESOURCE_TYPE targetResourceType) {
    return new ArrayList<>(
        sourceGrants.stream()
            .map(
                originalGrant ->
                    createGrant(
                        originalGrant.getName(),
                        originalGrant.getGroup(),
                        targetResourceId,
                        targetResourceType))
            .toList());
  }
}

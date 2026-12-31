package io.openaev.service.platform.roles;

import static io.openaev.database.specification.RoleSpecification.platformScope;
import static io.openaev.database.specification.ServiceAccountMembershipSpecification.extract;
import static io.openaev.service.account.PrivilegeEscalationValidator.addedOrRemoved;
import static io.openaev.service.account.PrivilegeEscalationValidator.assertCanAssignCapabilities;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import io.openaev.database.model.Capability;
import io.openaev.database.model.CapabilityScope;
import io.openaev.database.model.Role;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.RoleRepository;
import io.openaev.service.UserService;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
@Transactional(rollbackFor = Exception.class)
public class PlatformRoleService {

  private final RoleRepository roleRepository;
  private final GroupRepository groupRepository;
  private final UserService userService;
  // PlatformGroupService depends on this service.
  private final ObjectProvider<PlatformGroupService> platformGroupServiceProvider;

  // -- CREATE --

  public Role createPlatformRole(
      @NotBlank final String name,
      final String description,
      @NotNull final Set<Capability> capabilities) {
    assertCanAssignCapabilities(userService.currentUser(), capabilities, CapabilityScope.PLATFORM);
    Capability.validateForPlatformRole(capabilities);
    Role role = new Role();
    role.setName(name);
    role.setDescription(description);
    role.setCapabilities(capabilities);
    return roleRepository.save(role);
  }

  /**
   * Idempotently creates or updates a system-managed platform role under a fixed, well-known id
   * (used by the bootstrap to seed the platform administrators role). This is an internal seeding
   * path that keeps the role platform-scoped (no tenant); unlike the tenant-scoped role CRUD, it
   * does not run the reserved-id validation. Fails fast if a role already exists under the id but
   * is tenant-scoped, since {@code tenant_id} is {@code updatable=false} and silently reusing it
   * would grant incorrect, tenant-scoped privileges.
   */
  public Role ensureInternalPlatformRole(
      @NotBlank final String id,
      @NotBlank final String name,
      final String description,
      @NotNull final Set<Capability> capabilities) {
    Capability.validateForPlatformRole(capabilities);
    Role role = roleRepository.findById(id).orElseGet(Role::new);
    if (role.getTenant() != null) {
      throw new IllegalStateException(
          "Role " + id + " already exists as a tenant-scoped role; expected a platform role");
    }
    role.setId(id);
    role.setName(name);
    role.setDescription(description);
    role.setCapabilities(capabilities);
    return roleRepository.save(role);
  }

  // -- READ --

  @Transactional(readOnly = true)
  public Role findById(String id) {
    return roleRepository
        .findById(id)
        .filter(role -> role.getTenant() == null)
        .orElseThrow(() -> new EntityNotFoundException("Platform role not found: " + id));
  }

  @Transactional(readOnly = true)
  public long countServiceAccounts(@NotBlank final String roleId) {
    // Not findById: a self-call would bypass the Spring proxy.
    if (roleRepository.findAllByIdInAndTenantIsNull(List.of(roleId)).isEmpty()) {
      throw new EntityNotFoundException("Platform role not found: " + roleId);
    }
    return userService.countServiceAccountsOfRole(roleId);
  }

  @Transactional(readOnly = true)
  public List<Role> findByIds(List<String> ids) {
    return roleRepository.findAllByIdInAndTenantIsNull(ids);
  }

  @Transactional(readOnly = true)
  public Page<Role> search(@NotNull SearchPaginationInput searchPaginationInput) {
    var serviceAccounts = extract(searchPaginationInput.getFilterGroup());
    return buildPaginationJPA(
        (Specification<Role> spec, org.springframework.data.domain.Pageable pageable) ->
            roleRepository.findAll(
                platformScope().and(spec).and(serviceAccounts.onRoles()), pageable),
        searchPaginationInput,
        Role.class);
  }

  // -- UPDATE --

  /**
   * Updates a platform role. The current user holds, at the platform level, every capability the
   * update adds or removes. The row of the role stays locked until the transaction ends: two
   * updates of one role run one after the other, and the second one decides on the capabilities the
   * first one committed.
   */
  public Role updatePlatformRole(
      @NotBlank final String roleId,
      @NotBlank final String name,
      final String description,
      @NotNull final Set<Capability> capabilities) {
    Set<Capability> scopedCapabilities = Capability.filterForPlatformRole(capabilities);
    // Before the load: the session may hold a copy of the role loaded earlier in the request.
    lockPlatformRoles(List.of(roleId));
    Role role = findById(roleId);
    Set<Capability> changed =
        addedOrRemoved(
            storedCapabilitiesOf(roleId), Capability.resolveWithParents(scopedCapabilities));
    assertCanAssignCapabilities(userService.currentUser(), changed, CapabilityScope.PLATFORM);
    role.setName(name);
    role.setDescription(description);
    role.setCapabilities(scopedCapabilities);
    return roleRepository.save(role);
  }

  /**
   * Locks the rows of the platform roles until the transaction ends, in ascending id order. A
   * writer of the links of a group locks the group first, then every role it links or unlinks: the
   * insert of a link reads its role, then its group, so a writer that held a role and waited for a
   * group would wait for the writer of that group.
   *
   * @throws EntityNotFoundException when one of the ids is not a platform role
   */
  public void lockPlatformRoles(@NotNull final Collection<String> roleIds) {
    Set<String> uniqueRoleIds = new HashSet<>(roleIds);
    if (!uniqueRoleIds.isEmpty()
        && roleRepository.lockPlatformRows(uniqueRoleIds).size() != uniqueRoleIds.size()) {
      throw new EntityNotFoundException("One or more Role not found in: " + uniqueRoleIds);
    }
  }

  /**
   * The capabilities the platform roles hold in the database, whatever copy the session holds. Read
   * under the locks of {@link #lockPlatformRoles}, in the transaction of the write.
   */
  public Set<Capability> findStoredCapabilities(@NotNull final Collection<String> roleIds) {
    return roleIds.isEmpty() ? Set.of() : roleRepository.findPlatformCapabilitiesByIdIn(roleIds);
  }

  // -- DELETE --

  /**
   * Deletes a platform role and detaches it from its groups. The current user holds, at the
   * platform level, every capability the role carries. The rows of the role, of its groups and of
   * the roles they link stay locked until the transaction ends, as in {@link #updatePlatformRole}
   * and {@link PlatformGroupService#updateGroupRoles}. A group whose roles in the session differ
   * from its stored links is refused, see {@link PlatformGroupService#detachRole}.
   */
  public void delete(@NotBlank final String roleId) {
    PlatformGroupService platformGroupService = platformGroupServiceProvider.getObject();
    Set<String> roleIds = new HashSet<>(platformGroupService.lockGroupsLinkingRole(roleId));
    roleIds.add(roleId);
    lockPlatformRoles(roleIds);
    Role role = findById(roleId);
    Set<Capability> stored = storedCapabilitiesOf(roleId);
    assertCanAssignCapabilities(userService.currentUser(), stored, CapabilityScope.PLATFORM);
    platformGroupService.detachRole(groupRepository.findAllByRoles(role), role);
    roleRepository.delete(role);
  }

  /** The platform-level capabilities the role stores in the database, tenant-only ones left out. */
  private Set<Capability> storedCapabilitiesOf(String roleId) {
    return Capability.filterForPlatformRole(findStoredCapabilities(List.of(roleId)));
  }
}

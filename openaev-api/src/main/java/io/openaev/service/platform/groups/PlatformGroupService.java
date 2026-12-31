package io.openaev.service.platform.groups;

import static io.openaev.database.model.CapabilityScope.PLATFORM;
import static io.openaev.database.specification.GroupSpecification.platformScope;
import static io.openaev.database.specification.ServiceAccountMembershipSpecification.extract;
import static io.openaev.service.account.PrivilegeEscalationValidator.addedOrRemoved;
import static io.openaev.service.account.PrivilegeEscalationValidator.assertCanAssignCapabilities;
import static io.openaev.service.account.PrivilegeEscalationValidator.capabilitiesOfAllRoles;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toSet;

import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.GroupRepository.RoleLink;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.UserService;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.utils.ReferenceResolver;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class PlatformGroupService {

  private final GroupRepository groupRepository;
  private final PlatformRoleService platformRoleService;
  private final UserRepository userRepository;
  private final UserService userService;
  private final ReferenceResolver referenceResolver;
  private final MarkingClearanceCacheManager markingClearanceCacheManager;
  private final EntityManager entityManager;

  // -- CREATE --

  public Group createPlatformGroup(
      @NotBlank final String name, final String description, boolean defaultUserAssignation) {
    Group group = new Group();
    group.setName(name);
    group.setDescription(description);
    group.setDefaultUserAssignation(defaultUserAssignation);
    return groupRepository.save(group);
  }

  /**
   * Idempotently creates or updates a system-managed platform group (with the given roles) using a
   * deterministic id (used by the bootstrap to seed the platform administrators group). Keeps the
   * group platform-scoped (no tenant) and does not touch its membership. Fails fast if a group
   * already exists under the id but is tenant-scoped, since {@code tenant_id} is {@code
   * updatable=false} and silently reusing it would corrupt the platform scope invariant.
   */
  public Group ensureInternalPlatformGroupWithRoles(
      @NotBlank final String id,
      @NotBlank final String name,
      final String description,
      final List<Role> roles) {
    Group group = groupRepository.findById(id).orElseGet(Group::new);
    if (group.getTenant() != null) {
      throw new IllegalStateException(
          "Group " + id + " already exists as a tenant-scoped group; expected a platform group");
    }
    group.setId(id);
    group.setName(name);
    group.setDescription(description);
    group.setDefaultUserAssignation(false);
    group.setRoles(new ArrayList<>(roles));
    return groupRepository.save(group);
  }

  // -- READ --

  @Transactional(readOnly = true)
  public Group findById(@NotBlank final String id) {
    return groupRepository
        .findByIdAndTenantIsNull(id)
        .orElseThrow(() -> new EntityNotFoundException("Platform group not found: " + id));
  }

  @Transactional(readOnly = true)
  public Optional<Group> findByName(@NotBlank final String name) {
    return groupRepository.findByNameAndTenantIsNull(name);
  }

  /** Every platform group of this name, as the name is not unique. */
  @Transactional(readOnly = true)
  public List<Group> findAllByName(@NotBlank final String name) {
    return groupRepository.findAllByNameAndTenantIsNull(name);
  }

  @Transactional(readOnly = true)
  public Page<Group> search(@NotNull SearchPaginationInput searchPaginationInput) {
    var serviceAccounts = extract(searchPaginationInput.getFilterGroup());
    return buildPaginationJPA(
        (Specification<Group> spec, org.springframework.data.domain.Pageable pageable) ->
            groupRepository.findAll(
                platformScope().and(spec).and(serviceAccounts.onGroups()), pageable),
        searchPaginationInput,
        Group.class);
  }

  @Transactional(readOnly = true)
  public List<String> findUserIds(@NotBlank final String groupId) {
    return groupRepository.findUserIdsByGroupId(groupId);
  }

  @Transactional(readOnly = true)
  public Set<String> findRoleIds(@NotBlank final String groupId) {
    return groupRepository.findRoleIdsByGroupId(groupId);
  }

  // -- UPDATE --

  public Group updatePlatformGroup(
      @NotBlank final String groupId,
      @NotBlank final String name,
      final String description,
      boolean defaultUserAssignation) {
    Group group = findById(groupId);
    if (defaultUserAssignation && !group.isDefaultUserAssignation()) {
      assertCanAssignCapabilities(
          userService.currentUser(), capabilitiesOfRolesOf(group), PLATFORM);
    }
    group.setName(name);
    group.setDescription(description);
    group.setDefaultUserAssignation(defaultUserAssignation);
    return groupRepository.save(group);
  }

  /**
   * Replaces the roles of a platform group. The current user holds, at the platform level, every
   * capability of the roles that join or leave the group. The rows of the group and of those roles
   * stay locked until the transaction ends: two replacements of the roles of one group, or a
   * replacement and an update of one of those roles, run one after the other, and the second one
   * decides on what the first one committed.
   */
  public Set<String> updateGroupRoles(@NotBlank final String groupId, List<String> roleIds) {
    // Before the load: a group the session loaded earlier in the request fails the check of its
    // links in storedRoleIdsOf when its roles changed since.
    groupRepository.lockPlatformRows(List.of(groupId));
    Group group = findById(groupId);
    Set<String> uniqueRoleIds = new LinkedHashSet<>(roleIds);
    List<Role> roles = platformRoleService.findByIds(new ArrayList<>(uniqueRoleIds));
    if (roles.size() != uniqueRoleIds.size()) {
      throw new EntityNotFoundException("One or more Role not found in: " + uniqueRoleIds);
    }
    Set<String> storedRoleIds = storedRoleIdsOf(group);
    Set<String> linkedOrUnlinked = new HashSet<>(storedRoleIds);
    linkedOrUnlinked.addAll(uniqueRoleIds);
    platformRoleService.lockPlatformRoles(linkedOrUnlinked);
    // Read under the locks: the session may hold copies of these roles loaded earlier.
    Set<Capability> changedCapabilities =
        platformRoleService.findStoredCapabilities(addedOrRemoved(storedRoleIds, uniqueRoleIds));
    assertCanAssignCapabilities(userService.currentUser(), changedCapabilities, PLATFORM);
    group.setRoles(new ArrayList<>(roles));
    groupRepository.save(group);
    return groupRepository.findRoleIdsByGroupId(groupId);
  }

  public List<String> updateGroupUsers(@NotBlank final String groupId, List<String> userIds) {
    Group group = findById(groupId);
    assertCanAssignCapabilities(userService.currentUser(), capabilitiesOfRolesOf(group), PLATFORM);
    Set<String> uniqueUserIds = new LinkedHashSet<>(userIds);
    // Union of before and after: a user dropped from the group loses clearance (fail-open if the
    // stale entry survives), a user added gains it (fail-closed, but still wrong until evicted).
    Set<String> affected = new LinkedHashSet<>(group.getUsers().stream().map(User::getId).toList());
    affected.addAll(uniqueUserIds);

    group.setUsers(
        new ArrayList<>(
            referenceResolver.resolve(uniqueUserIds, User.class, userRepository::countByIdIn)));
    groupRepository.save(group);
    markingClearanceCacheManager.evictForUsers(affected);
    return groupRepository.findUserIdsByGroupId(groupId);
  }

  /**
   * Locks the rows of the platform groups that link the role until the transaction ends, in
   * ascending id order, and returns the platform roles they link: the roles a rewrite of their
   * links locks next (see {@link PlatformRoleService#lockPlatformRoles}).
   */
  public Set<String> lockGroupsLinkingRole(@NotBlank final String roleId) {
    List<String> groupIds = groupRepository.findPlatformGroupIdsByRoleId(roleId);
    if (groupIds.isEmpty()) {
      return Set.of();
    }
    return groupRepository.findPlatformRoleIdsByGroupIdIn(
        groupRepository.lockPlatformRows(groupIds));
  }

  /**
   * Locks the rows of the platform groups the users are members of, then of the platform roles they
   * link, each set in ascending id order, until the transaction ends, and returns the capabilities
   * those roles hold in the database. The caller locks the rows of the users first, so that no
   * membership is added between the read of the groups and their lock (see {@link
   * UserService#lockForWrite}).
   */
  public Set<Capability> lockPlatformGroupsOfMembers(@NotNull final Collection<String> userIds) {
    List<String> groupIds = groupRepository.findPlatformGroupIdsByUserIdIn(userIds);
    if (groupIds.isEmpty()) {
      return Set.of();
    }
    groupRepository.lockPlatformRows(groupIds);
    // Read from the join table, as storedRoleIdsByGroupId: a platform group links platform roles
    // only (the database refuses another link), and lockPlatformRoles reads them as such.
    Set<String> roleIds =
        groupRepository.findRoleLinksByGroupIdIn(groupIds).stream()
            .map(RoleLink::getRoleId)
            .collect(toSet());
    platformRoleService.lockPlatformRoles(roleIds);
    return platformRoleService.findStoredCapabilities(roleIds);
  }

  /**
   * Removes the role from the roles of the platform groups. Refuses, as {@link #updateGroupRoles}
   * does, when one of the groups has roles in the session that differ from its stored links: the
   * removal rewrites every link of a group from the copy the session holds.
   */
  public void detachRole(@NotNull final List<Group> groups, @NotNull final Role role) {
    Map<String, Set<String>> storedRoleIdsByGroupId = storedRoleIdsByGroupId(groups);
    groups.forEach(
        group ->
            capabilitiesOfAllRoles(
                group, storedRoleIdsByGroupId.getOrDefault(group.getId(), Set.of())));
    groups.forEach(group -> group.getRoles().remove(role));
  }

  // -- DELETE --

  /**
   * Deletes a platform group. The current user holds, at the platform level, every capability of
   * the roles of the group. The rows of the group and of its roles stay locked until the
   * transaction ends, as in {@link #updateGroupRoles}.
   */
  public void delete(@NotBlank final String groupId) {
    // Before the load, as in updateGroupRoles.
    groupRepository.lockPlatformRows(List.of(groupId));
    Group group = findById(groupId);
    Set<String> storedRoleIds = storedRoleIdsOf(group);
    platformRoleService.lockPlatformRoles(storedRoleIds);
    Set<Capability> capabilities = platformRoleService.findStoredCapabilities(storedRoleIds);
    assertCanAssignCapabilities(userService.currentUser(), capabilities, PLATFORM);
    List<String> members = group.getUsers().stream().map(User::getId).toList();
    // User.groups is EAGER, so loading group.getUsers() above already pulled each member's own
    // groups collection into this session, a second mapping of the same join table owned from the
    // user side. Detaching each member drops it from this session's managed set without editing
    // that collection, so nothing is flushed through it: there is no stale reference to the group
    // once it is gone, and no rewrite of a membership set this delete never means to touch.
    // Deleting the group removes the join rows it owns on its own side (Group.users).
    group.getUsers().forEach(entityManager::detach);
    groupRepository.delete(group);
    // Deleting the group revokes whatever markings it granted, for every member at once.
    markingClearanceCacheManager.evictForUsers(members);
  }

  private Set<Capability> capabilitiesOfRolesOf(Group group) {
    return capabilitiesOfAllRoles(group, groupRepository.findRoleIdsByGroupId(group.getId()));
  }

  /**
   * The ids of the roles the group links to; refuses when a role cannot be read through the group,
   * so a set of roles computed from them is complete.
   */
  private Set<String> storedRoleIdsOf(Group group) {
    Set<String> storedRoleIds = groupRepository.findRoleIdsByGroupId(group.getId());
    capabilitiesOfAllRoles(group, storedRoleIds);
    return storedRoleIds;
  }

  /** The ids of the roles each group links to, read in one query. */
  private Map<String, Set<String>> storedRoleIdsByGroupId(List<Group> groups) {
    if (groups.isEmpty()) {
      return Map.of();
    }
    return groupRepository
        .findRoleLinksByGroupIdIn(groups.stream().map(Group::getId).toList())
        .stream()
        .collect(groupingBy(RoleLink::getGroupId, mapping(RoleLink::getRoleId, toSet())));
  }
}

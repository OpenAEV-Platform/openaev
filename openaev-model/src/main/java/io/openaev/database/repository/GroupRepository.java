package io.openaev.database.repository;

import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface GroupRepository
    extends JpaRepository<Group, String>, JpaSpecificationExecutor<Group> {

  @NotNull
  Optional<Group> findById(@NotNull String id);

  @NotNull
  List<Group> findAllByRoles(Role role);

  // -- Platform-scoped --

  Optional<Group> findByIdAndTenantIsNull(String id);

  List<Group> findAllByTenantIsNull();

  Optional<Group> findByNameAndTenantIsNull(String name);

  List<Group> findAllByNameAndTenantIsNull(String name);

  // -- Tenant-scoped --

  Optional<Group> findByIdAndTenantId(String id, String tenantId);

  Optional<Group> findByIdAndTenantIdIn(String id, Collection<String> tenantIds);

  /**
   * The tenant groups among the given ids that belong to the given tenant. Refuses a null id list,
   * as {@code findAllById} does.
   */
  default List<Group> findAllByIdInTenant(Collection<String> ids, String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  List<Group> findAllByIdInAndTenantId(Collection<String> ids, String tenantId);

  List<Group> findAllByTenantId(String tenantId);

  Optional<Group> findByNameAndTenantId(String name, String tenantId);

  List<Group> findAllByTenantIdAndAutoNewMarkingTrue(String tenantId);

  List<Group> findAllByTenantIdAndProtectedGroupTrue(String tenantId);

  boolean existsByTenantIdAndAutoNewMarkingTrueAndUsersId(String tenantId, String userId);

  List<Group> findAllByTenantIdAndMarkingsId(String tenantId, String markingId);

  List<Group> findByTenantIdAndName(String tenantId, String name);

  @Query(value = "SELECT user_id FROM users_groups WHERE group_id = :groupId", nativeQuery = true)
  List<String> findUserIdsByGroupId(@Param("groupId") String groupId);

  @Query(value = "SELECT role_id FROM groups_roles WHERE group_id = :groupId", nativeQuery = true)
  Set<String> findRoleIdsByGroupId(@Param("groupId") String groupId);

  // Native: JPQL reaches groups_roles only through the groups and roles tables, the read these
  // links are compared with, as in findRoleIdsByGroupId. A read of the join table alone: no entity
  // is loaded or changed, so the listener chain has nothing to miss.
  @Query(
      value =
          "SELECT group_id AS groupId, role_id AS roleId FROM groups_roles"
              + " WHERE group_id IN (:groupIds) ORDER BY group_id, role_id",
      nativeQuery = true)
  List<RoleLink> findRoleLinksByGroupIdIn(@Param("groupIds") Collection<String> groupIds);

  @Query("SELECT g.id FROM Group g JOIN g.roles r WHERE r.id = :roleId AND g.tenant IS NULL")
  List<String> findPlatformGroupIdsByRoleId(@Param("roleId") String roleId);

  @Query(
      "SELECT DISTINCT g.id FROM Group g JOIN g.users u"
          + " WHERE u.id IN :userIds AND g.tenant IS NULL")
  List<String> findPlatformGroupIdsByUserIdIn(@Param("userIds") Collection<String> userIds);

  /** The platform roles the platform groups link. */
  @Query(
      "SELECT r.id FROM Group g JOIN g.roles r"
          + " WHERE g.id IN :groupIds AND g.tenant IS NULL AND r.tenant IS NULL")
  Set<String> findPlatformRoleIdsByGroupIdIn(@Param("groupIds") Collection<String> groupIds);

  // Native: JPA locks a row only by loading the entity, and a load hands back the copy the session
  // holds when it holds one. No entity is read or changed here, so the listener chain has nothing
  // to miss. FOR NO KEY UPDATE, as UserRepository.lockRow: the writers that take it queue on the
  // group, the foreign key checks of the rows that reference the group do not wait. Rows are locked
  // in ascending id order, so two writers locking overlapping sets queue on the first shared row.
  @Query(
      value =
          "SELECT g.group_id FROM groups g WHERE g.group_id IN (:groupIds) AND g.tenant_id IS NULL"
              + " ORDER BY g.group_id FOR NO KEY UPDATE",
      nativeQuery = true)
  List<String> lockPlatformRows(@Param("groupIds") Collection<String> groupIds);

  /** A row of {@code groups_roles}. */
  interface RoleLink {
    String getGroupId();

    String getRoleId();
  }
}

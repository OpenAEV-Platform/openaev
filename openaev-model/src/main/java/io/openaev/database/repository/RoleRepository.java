package io.openaev.database.repository;

import io.openaev.database.model.Capability;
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

@Repository
public interface RoleRepository
    extends JpaRepository<Role, String>, JpaSpecificationExecutor<Role> {

  @NotNull
  Optional<Role> findById(@NotNull String id);

  Optional<Role> findByIdAndTenantId(String id, String tenantId);

  List<Role> findAllByIdInAndTenantId(Collection<String> ids, String tenantId);

  List<Role> findAllByIdInAndTenantIsNull(Collection<String> ids);

  List<Role> findAllByTenantId(String tenantId);

  Optional<Role> findByIdAndTenantIdIn(String id, Collection<String> tenantIds);

  List<Role> findAllByTenantIdIn(Collection<String> tenantIds);

  List<Role> findByTenantIdAndName(String tenantId, String name);

  /**
   * The capabilities the platform roles hold in the database, whatever copy of them the session
   * holds.
   */
  @Query("SELECT c FROM Role r JOIN r.capabilities c WHERE r.id IN :roleIds AND r.tenant IS NULL")
  Set<Capability> findPlatformCapabilitiesByIdIn(@Param("roleIds") Collection<String> roleIds);

  // Native: the lock of GroupRepository.lockPlatformRows, on platform roles: no entity is read or
  // changed, so the listener chain has nothing to miss.
  @Query(
      value =
          "SELECT r.role_id FROM roles r WHERE r.role_id IN (:roleIds) AND r.tenant_id IS NULL"
              + " ORDER BY r.role_id FOR NO KEY UPDATE",
      nativeQuery = true)
  List<String> lockPlatformRows(@Param("roleIds") Collection<String> roleIds);
}

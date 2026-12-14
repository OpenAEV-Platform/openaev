package io.openaev.service.account;

import io.openaev.aop.PlatformWrite;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.User;
import io.openaev.processor.datapack.PresetTenantData;
import io.openaev.service.*;
import io.openaev.service.platform.groups.PlatformGroupService;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.service.tenants.TenantUserService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ensures the platform admin user holds full administrative privileges through admin groups: a
 * platform-scoped group (tenant = null) granting platform BYPASS and a per-tenant "Admin" group
 * granting tenant BYPASS, with the admin user enrolled in both.
 *
 * <p>New tenants get their default Admin/Manager/Observer groups seeded through the tenant
 * provisioning chain (see {@code V20260330_Default_tenant_data}). The default tenant, however, is
 * created by a Flyway migration and never goes through that chain, so a fresh platform ended up
 * with no admin group at all. The platform admin still bypasses RBAC through {@code user_admin =
 * true}, but the missing groups broke group-based administration parity with every other tenant.
 * This regression was introduced together with multi-tenancy (PR #4864).
 *
 * <p>The two scopes are both required: a tenant BYPASS only expands to tenant-scoped capabilities
 * (see {@link io.openaev.database.model.User#getCapabilities()}), so a platform-scoped admin group
 * is needed to grant the platform-only capabilities (tenants, platform settings, platform
 * users/groups/roles) through group membership rather than only via {@code user_admin}.
 *
 * <p>Bootstrapping the groups from {@link io.openaev.runner.InitAdminCommandLineRunner} is the only
 * place that runs after the admin user is guaranteed to exist, which is why the membership is wired
 * here rather than in the datapack.
 */
@Service
@Slf4j
public class AdminPrivilegeService extends AbstractPrivilegeService {

  /** Not a {@link ReservedServiceAccount}: this role and group are not reserved. */
  public static final WellKnownAccess ADMIN_ACCESS =
      new WellKnownAccess(
          "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d",
          PresetTenantData.ADMIN,
          "Full administrative access to the tenant.",
          Set.of(Capability.BYPASS),
          "2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e",
          PresetTenantData.ADMIN,
          "Tenant administrators.");

  /** Platform-scoped (tenant = null): its ids are stored as is, not derived per tenant. */
  public static final WellKnownAccess PLATFORM_ADMIN_ACCESS =
      new WellKnownAccess(
          "3c4d5e6f-7a8b-4c9d-8e0f-2a3b4c5d6e7f",
          "Admin",
          "Full administrative access to the platform.",
          Set.of(Capability.BYPASS),
          "4d5e6f7a-8b9c-4d0e-9f1a-3b4c5d6e7f8a",
          "Administrators",
          "Platform administrators.");

  private final PlatformRoleService platformRoleService;
  private final PlatformGroupService platformGroupService;

  @Autowired
  public AdminPrivilegeService(
      TenantRoleService tenantRoleService,
      TenantGroupService tenantGroupService,
      UserService userService,
      TenantUserService tenantUserService,
      MarkingClearanceCacheManager markingClearanceCacheManager,
      TenantWriteScopeResolver writeScopeResolver,
      UserGroupMembershipService userGroupMembershipService,
      PlatformRoleService platformRoleService,
      PlatformGroupService platformGroupService) {
    super(
        tenantRoleService,
        tenantGroupService,
        userService,
        tenantUserService,
        markingClearanceCacheManager,
        writeScopeResolver,
        userGroupMembershipService);
    this.platformRoleService = platformRoleService;
    this.platformGroupService = platformGroupService;
  }

  @Override
  protected WellKnownAccess wellKnownAccess() {
    return ADMIN_ACCESS;
  }

  @Override
  protected boolean receivesEveryMarking() {
    return true;
  }

  /**
   * Idempotently ensures the given tenant owns an admin group (with a BYPASS role), that the given
   * user belongs to that tenant, and that the user is a member of the group. Safe to call on every
   * platform startup.
   *
   * <p>The caller passes the already-resolved admin {@link User} (the bootstrap runner has just
   * created or loaded it) rather than an id, so the membership check never depends on re-fetching
   * the user through {@code UserService} - a service that some test contexts replace with a mock.
   *
   * @param ctx the scope the work runs under; it must contain {@code tenantId}, the tenant the role
   *     is written in
   * @param tenantId the tenant the group belongs to
   * @param adminUser the user to enroll as an administrator
   * @return the (created or existing) admin group
   */
  @Transactional
  public Group ensureAdminGroup(TxCtx ctx, String tenantId, User adminUser) {
    String writeTenant = writeScopeResolver.tenantForWrite(ctx, tenantId);
    Group group = tenantGroupService.protect(writeTenant, findOrCreateAdminGroup(writeTenant));
    tenantGroupService.receiveEveryMarking(writeTenant, group);
    if (userGroupMembershipService.addMembership(adminUser.getId(), group.getId())) {
      log.info(
          "Enrolled admin user {} into the '{}' group for tenant {}",
          adminUser.getId(),
          group.getName(),
          tenantId);
    }
    // Mirror AgentServiceAccountPrivilegeService: make sure the admin belongs to the tenant that
    // owns the group, so the self-heal also covers installs whose users_tenants row is missing. The
    // call is idempotent and clears the persistence context, so it runs after the group enrollment.
    tenantUserService.attachToTenant(adminUser.getId(), tenantId);
    return group;
  }

  /**
   * Idempotently ensures the given tenant owns its administrators group, protected (shown as a
   * Danger Zone, never deletable). An existing group (see {@link #findAdminGroup}) is only flagged:
   * its markings, its automatic marking assignment and its members are kept as the tenant
   * administrator set them. A missing group is recreated on the Admin role (found or created),
   * receiving every marking, with no member: the members of a deleted group cannot be recovered.
   *
   * @param ctx the scope the work runs under; it must contain {@code tenantId}
   * @param tenantId the tenant the group belongs to
   * @return the (created or existing) protected admin group
   */
  @Transactional
  public Group ensureProtectedAdminGroup(TxCtx ctx, String tenantId) {
    String writeTenant = writeScopeResolver.tenantForWrite(ctx, tenantId);
    return findAdminGroup(writeTenant)
        .map(group -> tenantGroupService.protect(writeTenant, group))
        .orElseGet(
            () -> {
              Group group = tenantGroupService.protect(writeTenant, createAdminGroup(writeTenant));
              tenantGroupService.receiveEveryMarking(writeTenant, group);
              return group;
            });
  }

  private Group findOrCreateAdminGroup(String tenantId) {
    return findAdminGroup(tenantId).orElseGet(() -> createAdminGroup(tenantId));
  }

  /**
   * The tenant's administrators group: the well-known group, else the group already protected, else
   * a group holding a BYPASS role whatever its name (a renamed seeded group keeps its role),
   * preferring one named "Admin", then the lowest id.
   */
  private Optional<Group> findAdminGroup(String tenantId) {
    String groupId = getUUIDFromName(ADMIN_ACCESS.groupId(), tenantId);
    return tenantGroupService
        .findByIdAndTenant(groupId, tenantId)
        .or(() -> tenantGroupService.findProtectedGroup(tenantId))
        .or(
            () ->
                tenantGroupService.findWithBypassRole(tenantId).stream()
                    .min(
                        Comparator.comparing(
                                (Group group) -> !ADMIN_ACCESS.groupName().equals(group.getName()))
                            .thenComparing(Group::getId)));
  }

  /** A new "Admin" group under the well-known id, on the tenant's Admin role (found or created). */
  private Group createAdminGroup(String tenantId) {
    Role role =
        tenantRoleService.findByNameOldestFirst(tenantId, ADMIN_ACCESS.roleName()).stream()
            .filter(Role::hasBypass)
            .findFirst()
            .orElseGet(() -> findOrCreateWellKnownRole(tenantId));
    return tenantGroupService.createInternalGroupWithRole(
        tenantId,
        getUUIDFromName(ADMIN_ACCESS.groupId(), tenantId),
        wellKnownGroupInput(),
        new ArrayList<>(List.of(role)));
  }

  /** The well-known Admin role as it is, or created when missing: never modified. */
  private Role findOrCreateWellKnownRole(String tenantId) {
    String roleId = getUUIDFromName(ADMIN_ACCESS.roleId(), tenantId);
    return tenantRoleService
        .findByIdAndTenant(roleId, tenantId)
        .orElseGet(
            () ->
                tenantRoleService.createRoleInternal(
                    roleId,
                    ADMIN_ACCESS.roleName(),
                    ADMIN_ACCESS.roleDescription(),
                    ADMIN_ACCESS.capabilities(),
                    tenantId));
  }

  /**
   * Idempotently ensures a platform-scoped (tenant = null) admin group granting platform BYPASS
   * exists and that the given user is a member. Unlike a tenant BYPASS, a platform BYPASS expands
   * to the platform-only capabilities (tenants, platform settings, platform users/groups/roles).
   * Safe to call on every platform startup.
   *
   * <p>Writes a platform row of {@code roles} ({@code tenant_id IS NULL}), so it runs as a
   * platform-write transaction: the marker belongs to this method, and {@code ctx} is the scope the
   * caller's transaction already carries.
   *
   * @param ctx the scope of the transaction, only read by the platform-write aspect
   * @param adminUser the user to enroll as a platform administrator
   * @return the (created or existing) platform admin group
   */
  @Transactional
  @PlatformWrite
  public Group ensurePlatformAdminGroup(TxCtx ctx, User adminUser) {
    Role role =
        platformRoleService.ensureInternalPlatformRole(
            PLATFORM_ADMIN_ACCESS.roleId(),
            PLATFORM_ADMIN_ACCESS.roleName(),
            PLATFORM_ADMIN_ACCESS.roleDescription(),
            PLATFORM_ADMIN_ACCESS.capabilities());
    Group group =
        platformGroupService.ensureInternalPlatformGroupWithRoles(
            PLATFORM_ADMIN_ACCESS.groupId(),
            PLATFORM_ADMIN_ACCESS.groupName(),
            PLATFORM_ADMIN_ACCESS.groupDescription(),
            List.of(role));
    if (userGroupMembershipService.addMembership(adminUser.getId(), group.getId())) {
      log.info(
          "Enrolled admin user {} into the platform '{}' group",
          adminUser.getId(),
          PLATFORM_ADMIN_ACCESS.groupName());
    }
    return group;
  }
}

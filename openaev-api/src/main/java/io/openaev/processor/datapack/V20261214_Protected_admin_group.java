package io.openaev.processor.datapack;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.service.DataPackService;
import io.openaev.service.account.AdminPrivilegeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Protects the administrators group of every tenant (shown as a Danger Zone, never deletable), and
 * restores it where it was deleted.
 *
 * <p>The group is resolved by {@link AdminPrivilegeService#ensureProtectedAdminGroup}: the
 * well-known group, else a group already protected, else a group holding a BYPASS role whatever its
 * name (a renamed seeded group is found by its role), preferring one named "Admin". An existing
 * group is only flagged: its markings and members are kept. A restored group is named "Admin",
 * receives every marking and has no member: the members of the deleted group cannot be recovered.
 * The default tenant's platform administrator is enrolled again by the bootstrap at every start.
 *
 * <p>Runs for tenants created later too, after {@link V20260330_Default_tenant_data} seeded their
 * Admin group, which it adopts.
 */
@Component
@Slf4j
public class V20261214_Protected_admin_group extends DataPack {

  private final AdminPrivilegeService adminPrivilegeService;

  public V20261214_Protected_admin_group(
      DataPackService dataPackService, AdminPrivilegeService adminPrivilegeService) {
    super(dataPackService);
    this.adminPrivilegeService = adminPrivilegeService;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    try {
      adminPrivilegeService.ensureProtectedAdminGroup(
          TxCtx.forTenant(tenant.getId()), tenant.getId());
      return true;
    } catch (Exception e) {
      log.error("Unexpected error during DataPack 20261214 initialization.", e);
      return false;
    }
  }
}

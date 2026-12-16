package io.openaev.processor.datapack;

import io.openaev.database.model.Tenant;
import io.openaev.service.DataPackService;
import io.openaev.service.TenantGroupService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Protects the "Admin" group of every tenant: shown as a Danger Zone, never deletable.
 *
 * <p>The group is found as {@link V20261028_Groups_receiving_every_marking} finds the group that
 * receives every marking: by the name "Admin" in the tenant. Only the protection flag changes; its
 * markings, roles and members are kept. A tenant without an "Admin" group (deleted or renamed
 * before this version) is left as it is: restoring it is out of scope here.
 *
 * <p>Runs for tenants created later too, after {@link V20260330_Default_tenant_data} seeded their
 * "Admin" group.
 */
@Component
@Slf4j
public class V20261214_Protected_admin_group extends DataPack {

  private final TenantGroupService tenantGroupService;

  public V20261214_Protected_admin_group(
      DataPackService dataPackService, TenantGroupService tenantGroupService) {
    super(dataPackService);
    this.tenantGroupService = tenantGroupService;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    try {
      String tenantId = tenant.getId();
      tenantGroupService
          .findByNameAndTenantId(PresetTenantData.ADMIN, tenantId)
          .ifPresent(group -> tenantGroupService.protect(tenantId, group));
      return true;
    } catch (Exception e) {
      log.error("Unexpected error during DataPack 20261214 initialization.", e);
      return false;
    }
  }
}

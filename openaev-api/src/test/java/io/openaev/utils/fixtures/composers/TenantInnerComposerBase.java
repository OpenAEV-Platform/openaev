package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantBase;

/**
 * Base of the composers of a tenant row. The fixtures stamp the default tenant, so the default is
 * what a row carries when nobody chose a tenant for it. A row takes the tenant of its parent
 * composer unless:
 *
 * <ul>
 *   <li>the test called {@code withTenant} on it, whatever the tenant: that is how a test builds a
 *       child of the default tenant under a parent of another tenant on purpose;
 *   <li>the entity carries a tenant other than the default one.
 * </ul>
 */
public abstract class TenantInnerComposerBase<T extends TenantBase> extends InnerComposerBase<T>
    implements TenantInheritor {
  private boolean tenantChosen = false;

  /** The implementation of {@code withTenant}: the test names the tenant of this row. */
  protected final void chooseTenant(Tenant tenant) {
    get().setTenant(tenant);
    tenantChosen = true;
  }

  @Override
  public void inheritTenant(Tenant parentTenant) {
    if (tenantChosen) {
      return;
    }
    Tenant own = get().getTenant();
    if (own == null || Tenant.DEFAULT_TENANT_UUID.equals(own.getId())) {
      get().setTenant(parentTenant);
    }
  }

  /**
   * The tenant of this row, once resolved: an unattributed write fails on the not-null tenant
   * column, so a row nobody attributed takes the default one. Called by persist, before the
   * children are given this tenant.
   */
  protected final Tenant resolveTenant() {
    if (get().getTenant() == null) {
      get().setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    }
    return get().getTenant();
  }
}

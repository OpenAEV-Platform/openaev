package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.Tenant;

/**
 * A composer that can be given the tenant of the parent composer that persists it. A parent calls
 * {@link #inheritTenant} on each child just before persisting it, once the parent's own tenant is
 * resolved.
 */
public interface TenantInheritor {

  /**
   * Takes the tenant of the parent, unless the test chose another one for this row: with {@code
   * withTenant}, or by setting a tenant other than the default on the entity.
   */
  void inheritTenant(Tenant parentTenant);
}

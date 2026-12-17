package io.openaev.database.model;

import jakarta.annotation.Nonnull;

/**
 * Entity always scoped to a single tenant ({@code tenant_id NOT NULL}). The writer names the tenant
 * explicitly: a persist that names none fails on the column. A native insert lists {@code
 * tenant_id}: several legacy tenant columns carry a database default of the default tenant.
 *
 * @see DualScopeBase
 */
public interface TenantBase extends Base {

  @Nonnull
  Tenant getTenant();

  void setTenant(@Nonnull Tenant tenant);
}

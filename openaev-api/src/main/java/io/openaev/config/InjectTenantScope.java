package io.openaev.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code TxCtx} controller parameter of an inject route whose scope, when the request names
 * no tenant, is the tenant of the inject named by the {@code {injectId}} path variable, provided
 * the caller is a member of it.
 *
 * <p>Without it, a caller of several tenants that sends no selector on the non-prefixed route is
 * scoped to the default tenant ({@link RequireTenantSelector}): {@code @AccessControl} then loads
 * the inject in the default tenant and answers 404 for an inject of any other tenant, even one the
 * caller holds every right in. An injector calling back for its inject knows the inject, not its
 * tenant, so the inject is the natural selector.
 *
 * <p>Rights stay the boundary: the inject's tenant ({@link InjectTenantLocator}) is used only when
 * it is one of the caller's memberships. An unknown inject and an inject of a tenant the caller is
 * not a member of both fall back to the standard caller-authorized resolution, so they answer alike
 * and the route discloses nothing about other tenants. A request that names a tenant (the {@code
 * {tenantId}} path variable or the {@code X-Tenant-Ids} header) keeps the standard resolution: an
 * explicit selector always wins.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface InjectTenantScope {}

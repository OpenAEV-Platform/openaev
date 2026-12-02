package io.openaev.config;

import static io.openaev.config.SessionHelper.ANONYMOUS_USER;

import io.openaev.aop.AccessControl;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.TenantAccessDeniedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Interceptor that extracts the {@code tenantId} path variable from any request matching {@code
 * /api/tenants/{tenantId}/**} and validates that the authenticated user belongs to that tenant. It
 * sets no tenant on the thread: a handler takes the tenant of its request from the {@code TxCtx}
 * argument the resolver builds.
 *
 * <p>A caller of no tenant passes only on an open handler ({@code skipRBAC}) that carries {@link
 * OpenToCallerOfNoTenant} itself. Every other handler needs a caller who belongs to the tenant of
 * the path.
 *
 * <p>The membership check is skipped for endpoints operating on the tenant resource itself (i.e.
 * annotated with {@code @AccessControl(resourceType = TENANT)}, such as tenant
 * update/delete/reactivate). For those, the {@code tenantId} is the managed target rather than a
 * scope the caller must belong to; authorization is enforced by the RBAC capability check ({@code
 * MANAGE_TENANTS}/{@code DELETE_TENANTS}) in the {@code AccessControlAspect}.
 */
@Component
@RequiredArgsConstructor
public class TenantInterceptor implements HandlerInterceptor {

  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final TenantUriUtils tenantUriUtils;

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (targetsTenantResource(handler)) {
      return true;
    }
    tenantUriUtils
        .getTenantIdFromRequestUrl(request)
        .ifPresent(
            tenantId -> {
              Authentication authentication =
                  SecurityContextHolder.getContext().getAuthentication();
              if (authentication != null
                  && authentication.isAuthenticated()
                  && !ANONYMOUS_USER.equals(authentication.getPrincipal())) {
                OpenAEVPrincipal principal = (OpenAEVPrincipal) authentication.getPrincipal();
                if (!tenantMembershipCacheManager.existsByUserIdAndTenantId(
                        principal.getId(), tenantId)
                    && !isOpenRouteOfCallerWithoutTenant(handler, principal)) {
                  throw new TenantAccessDeniedException(tenantId);
                }
              }
            });
    return true;
  }

  private boolean isOpenRouteOfCallerWithoutTenant(Object handler, OpenAEVPrincipal principal) {
    if (!(handler instanceof HandlerMethod handlerMethod)) {
      return false;
    }
    AccessControl accessControl = handlerMethod.getMethodAnnotation(AccessControl.class);
    return accessControl != null
        && accessControl.skipRBAC()
        && handlerMethod.getMethod().isAnnotationPresent(OpenToCallerOfNoTenant.class)
        && tenantMembershipCacheManager.findTenantIdsByUserId(principal.getId()).isEmpty();
  }

  /**
   * Returns {@code true} when the target handler operates on the tenant resource itself, i.e. it is
   * annotated with {@code @AccessControl(resourceType = TENANT)}.
   */
  private boolean targetsTenantResource(Object handler) {
    if (handler instanceof HandlerMethod handlerMethod) {
      AccessControl accessControl = handlerMethod.getMethodAnnotation(AccessControl.class);
      return accessControl != null && accessControl.resourceType() == ResourceType.TENANT;
    }
    return false;
  }
}

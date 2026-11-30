package io.openaev.aop;

import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;

import io.openaev.config.SessionHelper;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.User;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.exception.TenantScopeForbiddenException;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Aspect
@Component
// Innermost of the chain: inner to the audit aspect (LP-1) and, crucially, to both tenant scoping
// aspects (LP-3 / LP-2). The permission check below loads entities to resolve a resource's parent,
// so it must never run before the tenant scope of its own transaction has been written.
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
@Slf4j
public class AccessControlAspect {

  private final PermissionService permissionService;
  private final UserService userService;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;

  private final ExpressionParser parser = new SpelExpressionParser();

  @Before("@annotation(accessControl)")
  public void methodRBACVerification(JoinPoint joinPoint, AccessControl accessControl)
      throws AuthenticationException {
    // Enterprise Edition gating runs BEFORE the skipRBAC early return so that endpoints which
    // intentionally bypass RBAC (e.g. AI proxy endpoints scoped by configuration rather than per
    // resource) can still declare `@AccessControl(skipRBAC = true, isEnterpriseEdition = true)`
    // and have the aspect actually enforce the EE license check.
    if (accessControl.isEnterpriseEdition()) {
      if (enterpriseEditionService.isEnterpriseLicenseInactive(
          licenseCacheManager.getEnterpriseEditionInfo())) {
        throw new EnterpriseEditionException("Enterprise Edition license required");
      }
    }

    if (accessControl.skipRBAC()) {
      // If RBAC is disabled, skip the per-resource permission verification (EE gate above still
      // applies when requested).
      return;
    }

    MethodSignature signature = (MethodSignature) joinPoint.getSignature();
    String[] parameterNames = signature.getParameterNames();
    Object[] args = joinPoint.getArgs();
    Map<String, Object> paramMap;
    if (parameterNames == null || parameterNames.length == 0) {
      paramMap = Map.of();
    } else {
      paramMap = new HashMap<>();
      for (int i = 0; i < parameterNames.length; i++) {
        paramMap.put(parameterNames[i], args[i]);
      }
    }
    Method method = signature.getMethod();
    Optional<HttpMappingInfo> httpMappingInfo = getHttpMappingInfo(method, paramMap);

    // Create SpEL evaluation context to retrieve the resource ID if it exists
    EvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();

    // Add all method parameters to context
    for (int i = 0; i < parameterNames.length; i++) {
      context.setVariable(parameterNames[i], args[i]);
    }

    // Evaluate SpEL expressions to retrieve the resource ID if present
    String resourceId = "";
    if (!accessControl.resourceId().isEmpty()) {
      Expression exp = parser.parseExpression(accessControl.resourceId());
      resourceId =
          exp.getValue(context) != null
              ? Objects.requireNonNull(exp.getValue(context)).toString()
              : "";
    }

    // Retrieve principal from session or security context
    User principal = null;
    try {
      // Attempt to retrieve the principal from the security context
      principal = userService.currentUser();
    } catch (Exception e) {
      log.warn(String.format("Error retrieving current user: %s", e.getMessage()), e);
    }
    if (principal == null) {
      throw new AuthenticationException(
          "Access denied for user " + SessionHelper.currentUser().getId()) {};
    }

    // The method may work in any tenant of its TxCtx scope: the tenant the /api/tenants/{tenantId}/
    // route names, the tenants the X-Tenant-Ids header names, the run's tenant for an XTM One
    // callback, or every tenant the caller belongs to when the request selects none (narrowed to
    // the default tenant for a multi-tenant caller by a @RequireTenantSelector parameter). So the
    // caller must be authorized in each tenant of the scope, with the capabilities, the tenant
    // bypass and the grants it holds there: a grant counts in the tenant of the group that holds
    // it, and a platform group's grant in every tenant. A scope that names no tenant is decided on
    // the caller's platform rights. The resource's parent is resolved once, in the request's scope,
    // and never again per tenant.
    final User user = principal;
    TxCtx requestCtx = requestTxCtx(args);
    PermissionService.CheckedResource resource =
        permissionService.checkedResource(
            requestCtx, resourceId, accessControl.resourceType(), accessControl.actionPerformed());
    Predicate<User> permitted =
        caller ->
            accessControl.requireAdmin()
                ? permissionService.hasUserAdminPrivileges(caller)
                : permissionService.hasPermission(caller, httpMappingInfo, resource);

    Set<String> scopeTenants = tenantIdsFromHTTPCtx(requestCtx);
    boolean permittedSomewhere = false;
    boolean refusedSomewhere = false;
    if (scopeTenants.isEmpty()) {
      permittedSomewhere = permitted.test(permissionService.platformRightsOf(user));
      refusedSomewhere = !permittedSomewhere;
    }
    for (String tenantId : scopeTenants) {
      if (permitted.test(permissionService.rightsIn(user, tenantId))) {
        permittedSomewhere = true;
      } else {
        refusedSomewhere = true;
      }
      if (permittedSomewhere && refusedSomewhere) {
        break;
      }
    }
    if (!permittedSomewhere) {
      logDenied(principal, resourceId, accessControl);
      throw new ResponseStatusException(
          HttpStatus.FORBIDDEN, "Access denied for user: " + principal.getEmail()) {};
    }
    if (refusedSomewhere) {
      logDenied(principal, resourceId, accessControl);
      throw new TenantScopeForbiddenException();
    }
  }

  private static void logDenied(User principal, String resourceId, AccessControl accessControl) {
    log.warn(
        "Access denied for user: {} on resource: {} of type: {} and action: {}",
        principal.getId(),
        resourceId,
        accessControl.resourceType(),
        accessControl.actionPerformed());
  }

  /**
   * The controller method's own {@link TxCtx} argument, resolved by {@code TxCtxArgumentResolver}
   * before this advice runs: the tenants the caller is authorized in, and the scope {@link
   * PermissionService#checkedResource} loads a parent in. {@link TxCtx#missing()} when the method
   * declares none.
   */
  private static TxCtx requestTxCtx(Object[] args) {
    for (Object arg : args) {
      if (arg instanceof TxCtx ctx) {
        return ctx;
      }
    }
    return TxCtx.missing();
  }

  public record HttpMappingInfo(
      RequestMethod httpMethod, String[] paths, Map<String, Object> args) {}

  private Optional<HttpMappingInfo> getHttpMappingInfo(Method method, Map<String, Object> args) {
    if (method.isAnnotationPresent(GetMapping.class)) {
      GetMapping ann = method.getAnnotation(GetMapping.class);
      return Optional.of(new HttpMappingInfo(RequestMethod.GET, ann.value(), args));
    } else if (method.isAnnotationPresent(PostMapping.class)) {
      PostMapping ann = method.getAnnotation(PostMapping.class);
      return Optional.of(new HttpMappingInfo(RequestMethod.POST, ann.value(), args));
    } else if (method.isAnnotationPresent(PutMapping.class)) {
      PutMapping ann = method.getAnnotation(PutMapping.class);
      return Optional.of(new HttpMappingInfo(RequestMethod.PUT, ann.value(), args));
    } else if (method.isAnnotationPresent(DeleteMapping.class)) {
      DeleteMapping ann = method.getAnnotation(DeleteMapping.class);
      return Optional.of(new HttpMappingInfo(RequestMethod.DELETE, ann.value(), args));
    } else if (method.isAnnotationPresent(PatchMapping.class)) {
      PatchMapping ann = method.getAnnotation(PatchMapping.class);
      return Optional.of(new HttpMappingInfo(RequestMethod.PATCH, ann.value(), args));
    }
    return Optional.empty();
  }
}

package io.openaev.config;

import io.openaev.aop.AccessControl;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.rest.exception.TenantSelectorRequiredException;
import io.openaev.rest.exception.TenantSingleScopeRequiredException;
import io.openaev.security.token.XtmJwksExtractor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Resolves a {@link TxCtx} controller parameter from the request, then hands it to {@link
 * TenantScopeResolver} so the caller's rights, not the request, decide the scope. The selector is
 * taken from the URL path {@code {tenantId}} when present (it is the tenant of the resource being
 * addressed), otherwise from the {@code X-Tenant-Ids} header (one or more comma-separated ids),
 * otherwise empty (which resolves to the caller's full allowed set). The resolved {@code TxCtx} is
 * the value the transaction aspect writes into the tenant scope.
 *
 * <p>A {@link RunTenantScope}-annotated parameter is the one exception to "the caller decides": it
 * is a service-identity callback whose scope is derived from the parent autonomous run named by the
 * {@code {runId}} path variable, independent of the caller's selector or memberships (see the
 * annotation for why). Run-authoritative scope is a SERVICE-IDENTITY privilege: it is granted only
 * when the request authenticated as the verified XTM One cross-platform JWT caller (trusted issuer
 * + JWKS signature + audience, stamped by {@link
 * io.openaev.security.token.XtmJwksExtractor#CROSS_PLATFORM_ATTRIBUTE}). Any other authenticated
 * caller keeps the caller-authorized resolution, so knowing a run id can never let a normal
 * Enterprise-Edition user read or mutate a run in a tenant it does not belong to. The exception
 * also exists ONLY on the legacy non-prefixed route the orchestrator actually rides: when the
 * request addresses a tenant through the {@code {tenantId}} path variable (the tenant-prefixed
 * operator route), the standard caller-authorized resolution applies, so the prefixed API keeps its
 * uniform "the URL names the tenant, rights are the boundary" contract.
 */
@Component
@RequiredArgsConstructor
public class TxCtxArgumentResolver implements HandlerMethodArgumentResolver {

  static final String TENANT_ID_PATH_VARIABLE = "tenantId";
  static final String RUN_ID_PATH_VARIABLE = "runId";
  static final String INJECT_ID_PATH_VARIABLE = "injectId";
  public static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  private final TenantScopeResolver scopeResolver;
  private final TenantMembershipCacheManager membershipCache;
  private final AutonomousRunTenantLocator runTenantLocator;
  private final InjectTenantLocator injectTenantLocator;

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return TxCtx.class.equals(parameter.getParameterType());
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer mavContainer,
      NativeWebRequest webRequest,
      WebDataBinderFactory binderFactory) {
    if (parameter.hasParameterAnnotation(RunTenantScope.class) && !hasPathTenant(webRequest)) {
      return runTenantScope(parameter, webRequest);
    }
    return callerScope(parameter, webRequest);
  }

  /**
   * The standard caller-authorized resolution: the caller's rights, not the request, decide the
   * scope. The selector (path tenant / {@code X-Tenant-Ids} / empty) is validated against the
   * caller's memberships by {@link TenantScopeResolver}.
   *
   * <p>An anonymous caller is resolved separately by {@link #anonymousScope}: there is no caller
   * identity to check tenant membership against, so membership validation does not apply to it.
   */
  private TxCtx callerScope(MethodParameter parameter, NativeWebRequest webRequest) {
    if (SessionHelper.currentUser() instanceof OpenAEVAnonymous) {
      return anonymousScope(webRequest);
    }
    Set<String> selector = extractSelector(webRequest);
    Set<String> authorized =
        new LinkedHashSet<>(
            membershipCache.findTenantIdsByUserId(SessionHelper.currentUser().getId()));
    if (authorized.isEmpty() && isOpenRouteOfTenantPrefix(parameter, webRequest)) {
      return TxCtx.missing();
    }
    if (selector.isEmpty() && parameter.getParameterAnnotation(InjectTenantScope.class) != null) {
      selector = injectTenantSelector(webRequest, authorized);
    }
    RequireTenantSelector required = parameter.getParameterAnnotation(RequireTenantSelector.class);
    if (selector.isEmpty() && required != null) {
      selector = fallbackSelector(authorized, required.refuseAmbiguousCaller());
    }
    TxCtx resolved = scopeResolver.resolve(selector, authorized);
    if (required != null
        && required.singleTenant()
        && resolved instanceof TxCtx.Restricted restricted
        && restricted.tenantIds().size() > 1) {
      throw new TenantSingleScopeRequiredException();
    }
    return resolved;
  }

  /**
   * The selector an {@link InjectTenantScope} parameter takes when the request names no tenant: the
   * tenant of the inject its {@code {injectId}} path variable names, only when the caller is a
   * member of it. Empty otherwise (no inject id, unknown inject, inject of a tenant the caller does
   * not belong to), so the standard resolution applies and an unreachable inject answers exactly
   * like an unknown one.
   */
  private Set<String> injectTenantSelector(NativeWebRequest webRequest, Set<String> authorized) {
    String injectId = pathVariable(webRequest, INJECT_ID_PATH_VARIABLE);
    if (injectId == null || injectId.isBlank()) {
      return Set.of();
    }
    return injectTenantLocator
        .findInjectTenant(injectId.trim())
        .filter(authorized::contains)
        .map(Set::of)
        .orElse(Set.of());
  }

  /**
   * Whether the handler is open to every user ({@code skipRBAC}), carries {@link
   * OpenToCallerOfNoTenant} itself, and the request matched a route under the tenant prefix. This
   * is the rule of {@link TenantInterceptor}. A caller of no tenant gets the empty scope there,
   * never the path tenant.
   */
  private boolean isOpenRouteOfTenantPrefix(
      MethodParameter parameter, NativeWebRequest webRequest) {
    AccessControl accessControl = parameter.getMethodAnnotation(AccessControl.class);
    Object pattern =
        webRequest.getAttribute(
            HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    return accessControl != null
        && accessControl.skipRBAC()
        && parameter.getMethod() != null
        && parameter.getMethod().isAnnotationPresent(OpenToCallerOfNoTenant.class)
        && pattern instanceof String route
        && route.startsWith(TenantUriUtils.TENANT_BASE_PATH);
  }

  /**
   * Anonymous-caller resolution for {@code permitAll()} routes (agent installer/package/executable
   * downloads, phishing tracking, URL-access-token redirect, exercise/scenario player pages,
   * lessons, challenges - see {@code AppSecurityConfig}). These are reached with no {@link
   * org.springframework.security.core.Authentication} at all, so there is no principal to look up
   * tenant memberships for: {@link SessionHelper#currentUser()} returns {@link OpenAEVAnonymous},
   * whose id is the literal string {@code "anonymous"} and has zero rows in {@code users_tenants}.
   * Running the caller-authorized path for it would always resolve an empty authorized set, so a
   * path-addressed tenant (present on every one of these routes) would always be refused with
   * {@link io.openaev.rest.exception.TenantAccessDeniedException} - a regression from folding
   * {@link TxCtx} onto endpoints the v1 {@link TenantInterceptor} already made anonymous-safe by
   * trusting the path tenant outright, without a membership check.
   *
   * <p>This mirrors that same, long-standing v1 posture instead of reinventing one: the path tenant
   * (if the route names one) is trusted directly; deliberately does not consult the {@code
   * X-Tenant-Ids} header here, since an anonymous caller has no memberships to select from and only
   * a path-addressed tenant is a well-formed anonymous request. No path tenant resolves to {@link
   * TxCtx#missing()}, same as a caller-authorized request with an empty authorized set.
   */
  private TxCtx anonymousScope(NativeWebRequest webRequest) {
    String pathTenant = pathTenant(webRequest);
    return (pathTenant == null || pathTenant.isBlank())
        ? TxCtx.missing()
        : TxCtx.forTenant(pathTenant.trim());
  }

  /**
   * Service-identity scope for an orchestrator callback: the run's own tenant, read scope-free by
   * its {@code {runId}} path variable, never the caller's memberships. Run-authoritative scope is a
   * privilege of the VERIFIED service identity: only a request authenticated as the XTM One
   * cross-platform JWT caller (the marker {@link XtmJwksExtractor} stamps after validating issuer,
   * JWKS signature and audience) derives from the run; every other caller falls back to {@link
   * #callerScope} and stays inside its own tenant rights, which is what keeps a run id from acting
   * as a cross-tenant capability token. For the service caller an absent or unknown run yields
   * {@link TxCtx#missing()} (fail-closed), which the callback then surfaces as a 404 through its
   * own run lookup. Deliberately does NOT vary the response by {@code X-Tenant-Ids}: the derived
   * scope depends only on the run id already in the path, so the header is ignored here. Only
   * reachable on the legacy non-prefixed route: {@link #resolveArgument} keeps the tenant-prefixed
   * route on the caller-authorized resolution, so this derivation never overrides an explicitly
   * addressed tenant.
   */
  private TxCtx runTenantScope(MethodParameter parameter, NativeWebRequest webRequest) {
    if (!isCrossPlatformServiceCaller(webRequest)) {
      // Not the orchestrator: caller-authorized resolution, no cross-tenant reach.
      return callerScope(parameter, webRequest);
    }
    String runId = pathVariable(webRequest, RUN_ID_PATH_VARIABLE);
    if (runId == null || runId.isBlank()) {
      return TxCtx.missing();
    }
    return runTenantLocator
        .findRunTenant(runId.trim())
        .map(TxCtx::forTenant)
        .orElse(TxCtx.missing());
  }

  /**
   * Whether this request authenticated as the XTM One cross-platform service identity. The marker
   * is a server-side request attribute set exclusively by {@link XtmJwksExtractor} after full JWT
   * validation; it cannot be supplied by a client.
   */
  private boolean isCrossPlatformServiceCaller(NativeWebRequest webRequest) {
    return Boolean.TRUE.equals(
        webRequest.getAttribute(
            XtmJwksExtractor.CROSS_PLATFORM_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST));
  }

  /**
   * Fallback scope for single-tenant endpoints (composite-PK lookups, row attribution) when the
   * request carries no selector. An explicit selector is never mandatory: tenant-unaware API
   * clients (collectors, injectors, plain scripts) must keep working. A caller authorized on a
   * single tenant (every Community Edition deployment, single-tenant users in EE) is unambiguous
   * as-is; a multi-tenant caller falls back to the default tenant, the one a request that names
   * none stands for (issues #6331 / #6332). Only a multi-tenant caller without access to the
   * default tenant remains genuinely ambiguous and is refused (400), since silently picking one of
   * its tenants reads or writes the wrong one, unless the parameter resolves the caller's full
   * allowed set ({@link RequireTenantSelector#refuseAmbiguousCaller()}).
   */
  private static Set<String> fallbackSelector(
      Set<String> authorized, boolean refuseAmbiguousCaller) {
    if (authorized.size() <= 1) {
      // resolve() maps an empty selector to the caller's full allowed set, which is already a
      // single-tenant (or fail-closed empty) scope here.
      return Set.of();
    }
    if (authorized.contains(Tenant.DEFAULT_TENANT_UUID)) {
      return Set.of(Tenant.DEFAULT_TENANT_UUID);
    }
    if (!refuseAmbiguousCaller) {
      return Set.of();
    }
    throw new TenantSelectorRequiredException();
  }

  /**
   * The one tenant a request names, in its path or else in its {@code X-Tenant-Ids} header. Empty
   * when it names none or several: the response then stands for the default tenant. Names a tenant
   * the caller has not been checked against: use it for a request already resolved to a {@link
   * TxCtx}, which refuses a tenant the caller does not belong to.
   */
  public static Optional<String> tenantNamedBy(HttpServletRequest request) {
    Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
    String pathTenant =
        variables instanceof Map<?, ?> pathVariables
                && pathVariables.get(TENANT_ID_PATH_VARIABLE) instanceof String variable
            ? variable
            : null;
    Set<String> named = selectorOf(pathTenant, request.getHeader(TENANT_IDS_HEADER));
    return named.size() == 1 ? Optional.of(named.iterator().next()) : Optional.empty();
  }

  /** The tenants a request names: the one of its path, else the ones of its header. */
  private static Set<String> selectorOf(String pathTenant, String header) {
    if (pathTenant != null && !pathTenant.isBlank()) {
      return Set.of(pathTenant.trim());
    }
    if (header == null || header.isBlank()) {
      return Set.of();
    }
    return Arrays.stream(header.split(","))
        .map(String::trim)
        .filter(id -> !id.isEmpty())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private Set<String> extractSelector(NativeWebRequest webRequest) {
    String pathTenant = pathTenant(webRequest);
    if (pathTenant == null || pathTenant.isBlank()) {
      // The X-Tenant-Ids header can influence the scope, so the response must vary by it. A shared
      // cache must never serve one tenant's response to another for the same URL.
      markVaryByTenantHeader(webRequest);
    }
    return selectorOf(pathTenant, webRequest.getHeader(TENANT_IDS_HEADER));
  }

  private void markVaryByTenantHeader(NativeWebRequest webRequest) {
    HttpServletResponse response = webRequest.getNativeResponse(HttpServletResponse.class);
    if (response != null) {
      response.addHeader(HttpHeaders.VARY, TENANT_IDS_HEADER);
    }
  }

  private String pathTenant(NativeWebRequest webRequest) {
    return pathVariable(webRequest, TENANT_ID_PATH_VARIABLE);
  }

  /** Whether the request addresses a tenant through the tenant-prefixed route. */
  private boolean hasPathTenant(NativeWebRequest webRequest) {
    String pathTenant = pathTenant(webRequest);
    return pathTenant != null && !pathTenant.isBlank();
  }

  @SuppressWarnings("unchecked")
  private String pathVariable(NativeWebRequest webRequest, String key) {
    Map<String, String> pathVariables =
        (Map<String, String>)
            webRequest.getAttribute(
                HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    return pathVariables == null ? null : pathVariables.get(key);
  }
}

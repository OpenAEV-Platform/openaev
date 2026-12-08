package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.aop.AccessControl;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Tenant;
import io.openaev.rest.exception.TenantAccessDeniedException;
import io.openaev.rest.exception.TenantSelectorRequiredException;
import io.openaev.security.token.XtmJwksExtractor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Unit coverage for the no-selector fallback on selector-requiring endpoints. A selector is never
 * mandatory: tenant-unaware API clients (collectors, injectors, plain scripts) must keep working.
 * The Community Edition case (a caller authorized on a single tenant) cannot be reached by the
 * MockMvc integration test, whose seed always creates extra tenant memberships, so it is proven
 * here.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TxCtx no-selector fallback on selector-requiring endpoints")
class TxCtxArgumentResolverTest {

  private static final String USER_ID = "user-id";

  @Mock private TenantMembershipCacheManager membershipCache;
  @Mock private AutonomousRunTenantLocator runTenantLocator;
  @Mock private InjectTenantLocator injectTenantLocator;
  @Mock private MethodParameter parameter;
  @Mock private NativeWebRequest webRequest;

  private TxCtxArgumentResolver resolver;

  @BeforeEach
  void setUp() {
    resolver =
        new TxCtxArgumentResolver(
            new TenantScopeResolver(), membershipCache, runTenantLocator, injectTenantLocator);
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    // lenient: the run-tenant-scope path returns before it ever resolves the current user, so these
    // are unused by those cases (and MockitoExtension strict stubbing would otherwise flag them).
    lenient().when(principal.getId()).thenReturn(USER_ID);
    Authentication authentication = mock(Authentication.class);
    lenient().when(authentication.getPrincipal()).thenReturn(principal);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private void authorizeTenants(String... tenantIds) {
    when(membershipCache.findTenantIdsByUserId(USER_ID)).thenReturn(Arrays.asList(tenantIds));
  }

  private void requireSelector() {
    requireSelector("refusing");
  }

  /** Stubs the annotation of the parameter of one of the two handlers below. */
  private void requireSelector(String handler) {
    try {
      RequireTenantSelector annotation =
          getClass()
              .getDeclaredMethod(handler, TxCtx.class)
              .getParameters()[0]
              .getAnnotation(RequireTenantSelector.class);
      lenient()
          .when(parameter.getParameterAnnotation(RequireTenantSelector.class))
          .thenReturn(annotation);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unused")
  private void refusing(@RequireTenantSelector TxCtx ctx) {}

  @SuppressWarnings("unused")
  private void injectScopedHandler(
      @InjectTenantScope @RequireTenantSelector(singleTenant = true) TxCtx ctx) {}

  private InjectTenantScope injectScopeAnnotation() {
    try {
      return getClass()
          .getDeclaredMethod("injectScopedHandler", TxCtx.class)
          .getParameters()[0]
          .getAnnotation(InjectTenantScope.class);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unused")
  private void fullSet(@RequireTenantSelector(refuseAmbiguousCaller = false) TxCtx ctx) {}

  private TxCtx resolve() {
    return (TxCtx) resolver.resolveArgument(parameter, null, webRequest, null);
  }

  @Test
  @DisplayName("a single-tenant caller (Community Edition) resolves to its own tenant")
  void singleTenantCallerResolvesWithoutSelector() {
    authorizeTenants("tenant-1");
    requireSelector();

    assertThat(resolve().toGuc()).isEqualTo("tenant-1");
  }

  @Test
  @DisplayName("a multi-tenant caller authorized on the default tenant falls back to it")
  void multiTenantCallerFallsBackToDefaultTenant() {
    authorizeTenants("tenant-1", Tenant.DEFAULT_TENANT_UUID, "tenant-2");
    requireSelector();

    assertThat(resolve().toGuc()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
  }

  @Test
  @DisplayName("a multi-tenant caller without default-tenant access is the only refused case")
  void multiTenantCallerWithoutDefaultTenantIsRefused() {
    authorizeTenants("tenant-1", "tenant-2");
    requireSelector();

    assertThatThrownBy(this::resolve).isInstanceOf(TenantSelectorRequiredException.class);
  }

  @Test
  @DisplayName(
      "given a parameter that accepts the ambiguous caller, should resolve a multi-tenant caller"
          + " without default-tenant access to its full allowed set")
  void given_parameterAcceptingTheAmbiguousCaller_should_resolveItsFullAllowedSet() {
    // Arrange
    authorizeTenants("tenant-1", "tenant-2");
    requireSelector("fullSet");

    // Act
    TxCtx resolved = resolve();

    // Assert
    assertThat(resolved.toGuc()).isEqualTo("tenant-1,tenant-2");
  }

  @Test
  @DisplayName("without the annotation, no selector still yields the full allowed set")
  void withoutAnnotationNoSelectorYieldsFullSet() {
    authorizeTenants("tenant-1", "tenant-2");

    assertThat(resolve().toGuc()).isEqualTo("tenant-1,tenant-2");
  }

  @Nested
  @DisplayName("an inject-tenant-scoped parameter with no selector (#10371)")
  class InjectTenantScoped {

    private void injectScoped(String injectId) {
      requireSelector();
      lenient()
          .when(parameter.getParameterAnnotation(InjectTenantScope.class))
          .thenReturn(injectScopeAnnotation());
      lenient()
          .when(
              webRequest.getAttribute(
                  HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST))
          .thenReturn(Map.of("injectId", injectId));
    }

    @Test
    @DisplayName(
        "given a multi-tenant caller member of the inject's tenant, should resolve that tenant")
    void given_memberOfTheInjectTenant_should_resolveTheInjectTenant() {
      // Arrange
      authorizeTenants("tenant-1", Tenant.DEFAULT_TENANT_UUID, "tenant-2");
      injectScoped("inject-1");
      when(injectTenantLocator.findInjectTenant("inject-1")).thenReturn(Optional.of("tenant-2"));

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved.toGuc()).isEqualTo("tenant-2");
    }

    @Test
    @DisplayName(
        "given a caller without the default tenant, should resolve the inject's tenant, not refuse")
    void given_callerWithoutDefaultTenant_should_resolveTheInjectTenant() {
      // Arrange
      authorizeTenants("tenant-1", "tenant-2");
      injectScoped("inject-1");
      when(injectTenantLocator.findInjectTenant("inject-1")).thenReturn(Optional.of("tenant-1"));

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved.toGuc()).isEqualTo("tenant-1");
    }

    @Test
    @DisplayName(
        "given an inject of a tenant the caller is not a member of, should keep the standard"
            + " fallback")
    void given_injectOfAForeignTenant_should_keepTheStandardFallback() {
      // Arrange
      authorizeTenants("tenant-1", Tenant.DEFAULT_TENANT_UUID);
      injectScoped("inject-1");
      when(injectTenantLocator.findInjectTenant("inject-1")).thenReturn(Optional.of("foreign"));

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved.toGuc()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName("given an unknown inject, should keep the standard fallback")
    void given_unknownInject_should_keepTheStandardFallback() {
      // Arrange
      authorizeTenants("tenant-1", Tenant.DEFAULT_TENANT_UUID);
      injectScoped("ghost");
      when(injectTenantLocator.findInjectTenant("ghost")).thenReturn(Optional.empty());

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved.toGuc()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName("given an explicit selector, should never consult the inject's tenant")
    void given_explicitSelector_should_notConsultTheInject() {
      // Arrange
      authorizeTenants("tenant-1", "tenant-2");
      requireSelector();
      lenient()
          .when(parameter.getParameterAnnotation(InjectTenantScope.class))
          .thenReturn(injectScopeAnnotation());
      when(webRequest.getHeader(TxCtxArgumentResolver.TENANT_IDS_HEADER)).thenReturn("tenant-1");

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved.toGuc()).isEqualTo("tenant-1");
      verifyNoInteractions(injectTenantLocator);
    }
  }

  private void runTenantScoped() {
    when(parameter.hasParameterAnnotation(RunTenantScope.class)).thenReturn(true);
  }

  /**
   * Marks the request as the VERIFIED XTM One cross-platform service identity - the server-side
   * attribute {@link XtmJwksExtractor} stamps after fully validating the cross-platform JWT.
   * Without it a run-tenant-scoped callback falls back to caller-authorized resolution.
   */
  private void crossPlatformCaller() {
    // lenient: on the tenant-prefixed route the marker is never consulted (the route check wins
    // first), so the same helper also proves the prefixed route ignores the service identity.
    lenient()
        .when(
            webRequest.getAttribute(
                XtmJwksExtractor.CROSS_PLATFORM_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST))
        .thenReturn(Boolean.TRUE);
  }

  private void pathRunId(String runId) {
    pathVariables(Map.of("runId", runId));
  }

  private void pathVariables(Map<String, String> variables) {
    when(webRequest.getAttribute(
            HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST))
        .thenReturn(variables);
  }

  @Test
  @DisplayName(
      "a run-tenant-scoped callback from the verified service identity derives the run's own"
          + " tenant, ignoring the caller")
  void runTenantScopeDerivesTheParentRunTenant() {
    // The verified orchestrator is a member of two OTHER tenants and selected none of the run's;
    // the scope must still come from the run, so the callback acts on the run's tenant regardless
    // of the caller's memberships.
    runTenantScoped();
    crossPlatformCaller();
    pathRunId("run-1");
    when(runTenantLocator.findRunTenant("run-1")).thenReturn(Optional.of("run-owner-tenant"));

    assertThat(resolve().toGuc()).isEqualTo("run-owner-tenant");
  }

  @Test
  @DisplayName("a run-tenant-scoped callback for an unknown run is fail-closed (missing scope)")
  void runTenantScopeUnknownRunIsFailClosed() {
    runTenantScoped();
    crossPlatformCaller();
    pathRunId("ghost-run");
    when(runTenantLocator.findRunTenant("ghost-run")).thenReturn(Optional.empty());

    // Missing scope denies every row, so the callback's own run lookup then reports a 404.
    assertThat(resolve()).isInstanceOf(TxCtx.Missing.class);
  }

  @Test
  @DisplayName("a run-tenant-scoped callback without a {runId} path variable is fail-closed")
  void runTenantScopeWithoutRunIdPathVariableIsFailClosed() {
    // Defensive contract for a future handler that carries the annotation but names its path
    // variable differently: the derivation cannot identify the run, so it must deny everything
    // (the safe direction) rather than fall back to any caller-derived scope.
    runTenantScoped();
    crossPlatformCaller();
    pathVariables(Map.of());

    assertThat(resolve()).isInstanceOf(TxCtx.Missing.class);
    verifyNoInteractions(runTenantLocator);
  }

  @Test
  @DisplayName(
      "a run-tenant-scoped callback without the verified service identity is" + " caller-scoped")
  void runTenantScopeWithoutServiceIdentityFallsBackToCallerScope() {
    // The IDOR gate: @RunTenantScope means "derive from the run" only for the verified XTM One
    // cross-platform caller (the marker XtmJwksExtractor stamps after full JWT validation). Any
    // other authenticated caller resolves exactly like on a plain endpoint - its own memberships -
    // and the run's tenant is never even looked up, so a known run id gives an ordinary
    // Enterprise-Edition user no cross-tenant reach.
    runTenantScoped();
    pathRunId("run-1");
    authorizeTenants("tenant-1", "tenant-2");

    assertThat(resolve().toGuc()).isEqualTo("tenant-1,tenant-2");
    verifyNoInteractions(runTenantLocator);
  }

  @Test
  @DisplayName(
      "on the tenant-prefixed route the annotation is inert: the caller-authorized resolution"
          + " applies")
  void runTenantScopeOnTenantPrefixedRouteKeepsCallerAuthorizedResolution() {
    // The service-identity derivation exists only for the legacy non-prefixed callback route. A
    // request that addresses a tenant through the URL (the operator route) keeps the standard
    // "rights are the boundary" resolution: the scope is the addressed tenant, validated against
    // the caller's memberships, and the run's own tenant is never consulted.
    runTenantScoped();
    pathVariables(Map.of("tenantId", "tenant-1", "runId", "run-1"));
    authorizeTenants("tenant-1", "tenant-2");

    assertThat(resolve().toGuc()).isEqualTo("tenant-1");
    verifyNoInteractions(runTenantLocator);
  }

  @Test
  @DisplayName("on the tenant-prefixed route a tenant outside the caller's rights stays refused")
  void runTenantScopeOnTenantPrefixedRouteRefusesForeignTenant() {
    // The annotated handler must not become a caller-independent door on the prefixed route: a
    // caller addressing a tenant it is not a member of is refused exactly like on any other
    // prefixed endpoint, whatever tenant the run named by {runId} belongs to - even for the
    // verified service identity (the route check wins before the marker is ever consulted).
    runTenantScoped();
    crossPlatformCaller();
    pathVariables(Map.of("tenantId", "tenant-3", "runId", "run-1"));
    authorizeTenants("tenant-1", "tenant-2");

    assertThatThrownBy(this::resolve).isInstanceOf(TenantAccessDeniedException.class);
    verifyNoInteractions(runTenantLocator);
  }

  private void anonymousCaller() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName(
      "an anonymous caller on a tenant-prefixed permitAll() route trusts the path tenant, no"
          + " membership check")
  void anonymousCallerTrustsPathTenant() {
    // The permitAll() routes (agent installer, phishing tracking, URL-access redirect, player
    // pages...) have no caller identity to check tenant membership against, so the path tenant is
    // trusted outright.
    // Before this carve-out, membershipCache.findTenantIdsByUserId("anonymous") always returned
    // an empty authorized set, so this always threw TenantAccessDeniedException.
    anonymousCaller();
    pathVariables(Map.of("tenantId", "tenant-1"));

    assertThat(resolve().toGuc()).isEqualTo("tenant-1");
    verifyNoInteractions(membershipCache);
  }

  @Test
  @DisplayName("an anonymous caller on a non-tenant-prefixed route resolves to the missing scope")
  void anonymousCallerWithoutPathTenantIsMissing() {
    anonymousCaller();
    pathVariables(Map.of());

    assertThat(resolve()).isInstanceOf(TxCtx.Missing.class);
    verifyNoInteractions(membershipCache);
  }

  @Test
  @DisplayName(
      "an anonymous caller does not get to pick a tenant through the X-Tenant-Ids header - only"
          + " the path is trusted")
  void anonymousCallerIgnoresTenantIdsHeader() {
    // An anonymous caller has no memberships to select from, so unlike an authenticated caller,
    // the header is not a well-formed selector for it - only a path-addressed tenant is.
    anonymousCaller();
    pathVariables(Map.of());
    lenient().when(webRequest.getHeader("X-Tenant-Ids")).thenReturn("tenant-1");

    assertThat(resolve()).isInstanceOf(TxCtx.Missing.class);
    verifyNoInteractions(membershipCache);
  }

  @SuppressWarnings("unused")
  @AccessControl(skipRBAC = true)
  private void openRoute() {}

  @SuppressWarnings("unused")
  @AccessControl(skipRBAC = true)
  @OpenToCallerOfNoTenant
  private void openMarkedRoute() {}

  @SuppressWarnings("unused")
  @AccessControl(actionPerformed = Action.READ)
  @OpenToCallerOfNoTenant
  private void guardedRoute() {}

  /** Stubs the handler of the parameter and the route pattern the request matched. */
  private void route(String handler, String pattern) {
    try {
      Method method = getClass().getDeclaredMethod(handler);
      lenient()
          .when(parameter.getMethodAnnotation(AccessControl.class))
          .thenReturn(method.getAnnotation(AccessControl.class));
      lenient().when(parameter.getMethod()).thenReturn(method);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
    lenient()
        .when(
            webRequest.getAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST))
        .thenReturn(pattern);
  }

  @Nested
  @DisplayName("Caller of no tenant")
  class CallerOfNoTenant {

    private static final String PREFIXED = "/api/tenants/{tenantId}/tenant-settings";

    @Test
    @DisplayName(
        "given an open prefixed route, should resolve the missing scope, not the path tenant")
    void given_openPrefixedRoute_should_resolveTheMissingScope() {
      // Arrange
      authorizeTenants();
      route("openMarkedRoute", PREFIXED);
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act
      TxCtx resolved = resolve();

      // Assert
      assertThat(resolved).isInstanceOf(TxCtx.Missing.class);
      assertThat(resolved.toGuc()).isEmpty();
    }

    @Test
    @DisplayName("given an open prefixed route with no marker, should refuse the path tenant")
    void given_openPrefixedRouteWithoutMarker_should_refuseThePathTenant() {
      // Arrange
      authorizeTenants();
      route("openRoute", PREFIXED);
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act & Assert
      assertThatThrownBy(() -> resolve()).isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given a guarded prefixed route, should refuse the path tenant")
    void given_guardedPrefixedRoute_should_refuseThePathTenant() {
      // Arrange
      authorizeTenants();
      route("guardedRoute", PREFIXED);
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act & Assert
      assertThatThrownBy(() -> resolve()).isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given an open route outside the tenant prefix, should refuse the path tenant")
    void given_openRouteOutsideThePrefix_should_refuseThePathTenant() {
      // Arrange
      authorizeTenants();
      route("openMarkedRoute", "/api/phishing/{tenantId}/o/{token}");
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act & Assert
      assertThatThrownBy(() -> resolve()).isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given an open route and a tenant named by header, should refuse it")
    void given_openRouteAndHeader_should_refuseTheHeaderTenant() {
      // Arrange
      authorizeTenants();
      route("openMarkedRoute", "/api/bulk-operations");
      pathVariables(Map.of());
      when(webRequest.getHeader("X-Tenant-Ids")).thenReturn("tenant-1");

      // Act & Assert
      assertThatThrownBy(() -> resolve()).isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given a member of another tenant on an open route, should refuse the path tenant")
    void given_memberOfAnotherTenant_should_refuseThePathTenant() {
      // Arrange
      authorizeTenants("tenant-2");
      route("openMarkedRoute", PREFIXED);
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act & Assert
      assertThatThrownBy(() -> resolve()).isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName(
        "given an anonymous caller on an open prefixed route, should trust the path tenant")
    void given_anonymousCaller_should_trustThePathTenant() {
      // Arrange
      anonymousCaller();
      route("openRoute", PREFIXED);
      pathVariables(Map.of("tenantId", "tenant-1"));

      // Act & Assert
      assertThat(resolve().toGuc()).isEqualTo("tenant-1");
    }
  }
}

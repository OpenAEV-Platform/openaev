package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.aop.AccessControl;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.TenantAccessDeniedException;
import io.openaev.utils.RequestUtils;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

@DisplayName("TenantInterceptor")
class TenantInterceptorTest {

  private static final String TENANT_ID = "tenant-123";
  private static final String USER_ID = "user-1";

  private final TenantMembershipCacheManager tenantMembershipCacheManager =
      mock(TenantMembershipCacheManager.class);
  private final TenantUriUtils tenantUriUtils = new TenantUriUtils(new RequestUtils());
  private final TenantInterceptor interceptor =
      new TenantInterceptor(tenantMembershipCacheManager, tenantUriUtils);

  @BeforeEach
  @AfterEach
  void cleanup() {
    SecurityContextHolder.clearContext();
  }

  /** Targets of the handler-method cases: one tenant-scoped endpoint, one on the tenant itself. */
  static class Handlers {
    @AccessControl(resourceType = ResourceType.TENANT)
    public void onTheTenant() {}

    @AccessControl(resourceType = ResourceType.SCENARIO)
    public void onAScenario() {}

    @AccessControl(skipRBAC = true)
    public void openWithAScope(TxCtx ctx) {}

    @AccessControl(skipRBAC = true)
    public void openWithNoScope() {}

    @AccessControl(skipRBAC = true)
    @OpenToCallerOfNoTenant
    public void openAndMarked() {}

    @AccessControl(resourceType = ResourceType.SCENARIO)
    @OpenToCallerOfNoTenant
    public void guardedAndMarked() {}
  }

  private static HandlerMethod handler(String method) throws NoSuchMethodException {
    Method target =
        Arrays.stream(Handlers.class.getMethods())
            .filter(candidate -> candidate.getName().equals(method))
            .findFirst()
            .orElseThrow(NoSuchMethodException::new);
    return new HandlerMethod(new Handlers(), target);
  }

  private static MockHttpServletRequest tenantScopedRequest() {
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/api/tenants/" + TENANT_ID + "/x");
    request.setAttribute(
        HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("tenantId", TENANT_ID));
    return request;
  }

  private static void authenticateAsMember() {
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    when(principal.getId()).thenReturn(USER_ID);
    SecurityContextHolder.getContext()
        .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
  }

  @Nested
  @DisplayName("a request on the tenant-prefixed route")
  class PrefixedRoute {

    @Test
    @DisplayName("given_aMemberOfThePathTenant_should_letTheRequestProceed")
    void given_aMemberOfThePathTenant_should_letTheRequestProceed() throws Exception {
      // Arrange
      authenticateAsMember();
      when(tenantMembershipCacheManager.existsByUserIdAndTenantId(USER_ID, TENANT_ID))
          .thenReturn(true);

      // Act
      boolean proceeds =
          interceptor.preHandle(
              tenantScopedRequest(), new MockHttpServletResponse(), handler("onAScenario"));

      // Assert
      assertThat(proceeds).isTrue();
      verify(tenantMembershipCacheManager).existsByUserIdAndTenantId(USER_ID, TENANT_ID);
    }

    @Test
    @DisplayName("given_aCallerOutsideThePathTenant_should_refuseTheRequest")
    void given_aCallerOutsideThePathTenant_should_refuseTheRequest() throws Exception {
      // Arrange
      authenticateAsMember();
      when(tenantMembershipCacheManager.existsByUserIdAndTenantId(USER_ID, TENANT_ID))
          .thenReturn(false);
      HandlerMethod target = handler("onAScenario");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given_anEndpointOnTheTenantItself_should_skipTheMembershipCheck")
    void given_anEndpointOnTheTenantItself_should_skipTheMembershipCheck() throws Exception {
      // Arrange
      authenticateAsMember();

      // Act
      boolean proceeds =
          interceptor.preHandle(
              tenantScopedRequest(), new MockHttpServletResponse(), handler("onTheTenant"));

      // Assert
      assertThat(proceeds).isTrue();
      verifyNoInteractions(tenantMembershipCacheManager);
    }
  }

  @Nested
  @DisplayName("a caller of no tenant on the tenant-prefixed route")
  class CallerOfNoTenant {

    @BeforeEach
    void callerWithNoMembership() {
      authenticateAsMember();
      when(tenantMembershipCacheManager.existsByUserIdAndTenantId(USER_ID, TENANT_ID))
          .thenReturn(false);
      when(tenantMembershipCacheManager.findTenantIdsByUserId(USER_ID)).thenReturn(List.of());
    }

    @Test
    @DisplayName("given_anOpenHandlerWithAScopeAndNoMarker_should_refuseTheRequest")
    void given_anOpenHandlerWithAScopeAndNoMarker_should_refuseTheRequest() throws Exception {
      // Arrange
      HandlerMethod target = handler("openWithAScope");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given_anOpenHandlerWithNoScope_should_refuseTheRequest")
    void given_anOpenHandlerWithNoScope_should_refuseTheRequest() throws Exception {
      // Arrange
      HandlerMethod target = handler("openWithNoScope");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given_anOpenMarkedHandler_should_letTheRequestProceed")
    void given_anOpenMarkedHandler_should_letTheRequestProceed() throws Exception {
      // Act
      boolean proceeds =
          interceptor.preHandle(
              tenantScopedRequest(), new MockHttpServletResponse(), handler("openAndMarked"));

      // Assert
      assertThat(proceeds).isTrue();
    }

    @Test
    @DisplayName("given_aGuardedMarkedHandler_should_refuseTheRequest")
    void given_aGuardedMarkedHandler_should_refuseTheRequest() throws Exception {
      // Arrange
      HandlerMethod target = handler("guardedAndMarked");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given_aMemberOfAnotherTenantOnAnOpenMarkedHandler_should_refuseTheRequest")
    void given_aMemberOfAnotherTenantOnAnOpenMarkedHandler_should_refuseTheRequest()
        throws Exception {
      // Arrange
      when(tenantMembershipCacheManager.findTenantIdsByUserId(USER_ID))
          .thenReturn(List.of("another-tenant"));
      HandlerMethod target = handler("openAndMarked");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }

    @Test
    @DisplayName("given_aGuardedHandlerWithAScope_should_refuseTheRequest")
    void given_aGuardedHandlerWithAScope_should_refuseTheRequest() throws Exception {
      // Arrange
      HandlerMethod target = handler("onAScenario");

      // Act + Assert
      assertThatThrownBy(
              () ->
                  interceptor.preHandle(
                      tenantScopedRequest(), new MockHttpServletResponse(), target))
          .isInstanceOf(TenantAccessDeniedException.class);
    }
  }

  @Nested
  @DisplayName("a request on the non-prefixed route")
  class NonPrefixedRoute {

    @Test
    @DisplayName("given_noPathTenant_should_checkNoMembership")
    void given_noPathTenant_should_checkNoMembership() throws Exception {
      // Arrange
      authenticateAsMember();

      // Act
      boolean proceeds =
          interceptor.preHandle(
              new MockHttpServletRequest("GET", "/api/tags"),
              new MockHttpServletResponse(),
              handler("onAScenario"));

      // Assert
      assertThat(proceeds).isTrue();
      verifyNoInteractions(tenantMembershipCacheManager);
    }
  }
}

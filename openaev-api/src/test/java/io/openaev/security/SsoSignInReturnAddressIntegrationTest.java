package io.openaev.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.LOCATION;
import static org.springframework.http.HttpHeaders.REFERER;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.security.SecurityService;
import io.openaev.utils.fixtures.UserFixture;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The address a browser returns to once an SSO sign-in completes, through the security chain as the
 * platform wires it for OpenID Connect and for SAML2.
 *
 * <p>Rule: only a return address on the platform's own origin is used; otherwise the sign-in ends
 * on the default target.
 */
@TestPropertySource(
    properties = {
      "openaev.auth-openid-enable=true",
      "openaev.auth-saml2-enable=true",
      "spring.security.oauth2.client.registration.sso.client-id=platform-client",
      "spring.security.oauth2.client.registration.sso.client-secret=platform-secret",
      "spring.security.oauth2.client.registration.sso.authorization-grant-type=authorization_code",
      "spring.security.oauth2.client.registration.sso.scope=openid,profile,email",
      "spring.security.oauth2.client.registration.sso.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}",
      "spring.security.oauth2.client.provider.sso.authorization-uri=https://idp.example.com/authorize",
      "spring.security.oauth2.client.provider.sso.token-uri=https://idp.example.com/token",
      "spring.security.oauth2.client.provider.sso.jwk-set-uri=https://idp.example.com/jwks",
      "spring.security.oauth2.client.provider.sso.user-info-uri=https://idp.example.com/userinfo",
      "spring.security.oauth2.client.provider.sso.user-name-attribute=sub",
      "spring.security.saml2.relyingparty.registration.openaev.entity-id=https://openaev.test/saml2/service-provider-metadata",
      "spring.security.saml2.relyingparty.registration.openaev.acs.location=https://openaev.test/login/saml2/sso/openaev",
      "spring.security.saml2.relyingparty.registration.openaev.assertingparty.metadata-uri=classpath:saml/idp-metadata.xml",
      "spring.security.saml2.relyingparty.registration.openaev.assertingparty.singlesignon.sign-request=false"
    })
@DisplayName("SSO sign-in return address")
class SsoSignInReturnAddressIntegrationTest extends IntegrationTest {

  private static final String OTHER_ORIGIN_ADDRESS = "https://elsewhere.example.com/page";
  private static final String PLATFORM_PATH = "/admin/simulations";
  private static final String EMAIL = "jane@openaev.test";
  private static final String SAML_ACS_ROUTE = "/login/saml2/sso/openaev";
  private static final String OIDC_CALLBACK_ROUTE = "/login/oauth2/code/sso";
  private static final String DEFAULT_TARGET = "/";

  @Autowired private MockMvc mockMvc;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private List<SecurityFilterChain> securityFilterChains;

  @MockitoBean private SecurityService securityService;

  // -- helpers --

  /** The saved request is created by the real chain: an unauthenticated call carrying a Referer. */
  private Cookie[] sessionWithSavedReferer(String referer) throws Exception {
    var request = get("/api/me");
    if (referer != null) {
      request = request.header(REFERER, referer);
    }
    MvcResult result = mockMvc.perform(request).andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(401);
    return result.getResponse().getCookies();
  }

  private String platformAddress() {
    return openAEVConfig.getBaseUrl() + PLATFORM_PATH;
  }

  private static String signedSamlResponse() throws Exception {
    // The fixture of the SAML provider test is package private in another package.
    Class<?> fixture = Class.forName("io.openaev.config.security.SamlResponseFixture");
    Method signedResponse = fixture.getDeclaredMethod("signedResponse", String.class, Map.class);
    signedResponse.setAccessible(true);
    String xml = (String) signedResponse.invoke(null, EMAIL, Map.of());
    return Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
  }

  private MockHttpServletResponse samlSignIn(String referer) throws Exception {
    when(securityService.userManagement(eq(EMAIL), eq("openaev"), any(), any(), any(), any()))
        .thenReturn(savedUser());
    Cookie[] cookies = sessionWithSavedReferer(referer);
    return mockMvc
        .perform(post(SAML_ACS_ROUTE).param("SAMLResponse", signedSamlResponse()).cookie(cookies))
        .andReturn()
        .getResponse();
  }

  private static io.openaev.database.model.User savedUser() {
    io.openaev.database.model.User user = UserFixture.getUser("Jane", "Doe", EMAIL, false);
    user.setId("saml-user-id");
    return user;
  }

  /** The success handler exactly as the OpenID Connect login of the platform chain carries it. */
  private AuthenticationSuccessHandler wiredOidcSuccessHandler() {
    OAuth2LoginAuthenticationFilter filter =
        securityFilterChains.stream()
            .flatMap(chain -> chain.getFilters().stream())
            .filter(OAuth2LoginAuthenticationFilter.class::isInstance)
            .map(OAuth2LoginAuthenticationFilter.class::cast)
            .findFirst()
            .orElseThrow();
    return (AuthenticationSuccessHandler)
        ReflectionTestUtils.getField(
            filter, AbstractAuthenticationProcessingFilter.class, "successHandler");
  }

  private String oidcSignIn(String referer) throws Exception {
    MockHttpSession session = new MockHttpSession();
    MockHttpServletRequest original = new MockHttpServletRequest("GET", "/api/me");
    original.setSession(session);
    if (referer != null) {
      original.addHeader(REFERER, referer);
    }
    new HttpSessionRequestCache().saveRequest(original, new MockHttpServletResponse());

    MockHttpServletRequest callback = new MockHttpServletRequest("GET", OIDC_CALLBACK_ROUTE);
    callback.setSession(session);
    MockHttpServletResponse response = new MockHttpServletResponse();
    Authentication authentication =
        new OAuth2AuthenticationToken(
            new DefaultOAuth2User(
                AuthorityUtils.createAuthorityList("ROLE_USER"), Map.of("sub", "oidc-user"), "sub"),
            AuthorityUtils.createAuthorityList("ROLE_USER"),
            "sso");
    wiredOidcSuccessHandler().onAuthenticationSuccess(callback, response, authentication);
    return response.getHeader(LOCATION);
  }

  private MockHttpServletResponse oidcFailure(String referer) throws Exception {
    Cookie[] cookies = sessionWithSavedReferer(referer);
    return mockMvc
        .perform(
            get(OIDC_CALLBACK_ROUTE)
                .param("code", "authorization-code")
                .param("state", "unknown-state")
                .cookie(cookies))
        .andReturn()
        .getResponse();
  }

  // -- the chain carries the handlers --

  @Test
  @DisplayName("the platform chain carries the OpenID Connect login filter")
  void given_the_platform_chain_should_carry_the_oidc_login_filter() {
    assertThat(wiredOidcSuccessHandler())
        .isInstanceOf(SsoRefererAuthenticationSuccessHandler.class);
  }

  @Test
  @DisplayName("the platform chain carries the SAML2 login filter")
  void given_the_platform_chain_should_carry_the_saml2_login_filter() {
    List<String> filters =
        securityFilterChains.stream()
            .flatMap(chain -> chain.getFilters().stream())
            .map(Filter::getClass)
            .map(Class::getSimpleName)
            .toList();
    assertThat(filters).contains("Saml2WebSsoAuthenticationFilter");
  }

  // -- SAML2 success --

  @Test
  @DisplayName(
      "SAML2 sign-in ends on the default target when the saved address is on another origin")
  void given_saml_sign_in_with_a_saved_address_on_another_origin_should_end_on_the_default_target()
      throws Exception {
    MockHttpServletResponse response = samlSignIn(OTHER_ORIGIN_ADDRESS);

    assertThat(response.getHeader(LOCATION)).isEqualTo(DEFAULT_TARGET);
  }

  @Test
  @DisplayName("SAML2 sign-in ends on the default target when no address is saved")
  void given_saml_sign_in_with_no_saved_address_should_end_on_the_default_target()
      throws Exception {
    MockHttpServletResponse response = samlSignIn(null);

    assertThat(response.getHeader(LOCATION)).isEqualTo(DEFAULT_TARGET);
  }

  @Test
  @DisplayName("SAML2 sign-in returns to the saved address when it is on the platform origin")
  void given_saml_sign_in_with_a_saved_address_on_the_platform_origin_should_return_to_it()
      throws Exception {
    MockHttpServletResponse response = samlSignIn(platformAddress());

    assertThat(response.getHeader(LOCATION)).isEqualTo(platformAddress());
  }

  // -- OpenID Connect success --

  @Test
  @DisplayName(
      "OpenID Connect sign-in ends on the default target when the saved address is on another origin")
  void given_oidc_sign_in_with_a_saved_address_on_another_origin_should_end_on_the_default_target()
      throws Exception {
    assertThat(oidcSignIn(OTHER_ORIGIN_ADDRESS)).isEqualTo(DEFAULT_TARGET);
  }

  @Test
  @DisplayName("OpenID Connect sign-in ends on the default target when no address is saved")
  void given_oidc_sign_in_with_no_saved_address_should_end_on_the_default_target()
      throws Exception {
    assertThat(oidcSignIn(null)).isEqualTo(DEFAULT_TARGET);
  }

  @Test
  @DisplayName(
      "OpenID Connect sign-in returns to the saved address when it is on the platform origin")
  void given_oidc_sign_in_with_a_saved_address_on_the_platform_origin_should_return_to_it()
      throws Exception {
    assertThat(oidcSignIn(platformAddress())).isEqualTo(platformAddress());
  }

  // -- OpenID Connect failure, through the real callback route --

  @Test
  @DisplayName(
      "OpenID Connect failed sign-in does not redirect when the saved address is on another origin")
  void given_oidc_failed_sign_in_with_a_saved_address_on_another_origin_should_not_redirect()
      throws Exception {
    MockHttpServletResponse response = oidcFailure(OTHER_ORIGIN_ADDRESS);

    assertThat(response.getHeader(LOCATION)).isNull();
    assertThat(response.getStatus()).isEqualTo(401);
  }

  @Test
  @DisplayName("OpenID Connect failed sign-in does not redirect when no address is saved")
  void given_oidc_failed_sign_in_with_no_saved_address_should_not_redirect() throws Exception {
    MockHttpServletResponse response = oidcFailure(null);

    assertThat(response.getHeader(LOCATION)).isNull();
    assertThat(response.getStatus()).isEqualTo(401);
  }

  @Test
  @DisplayName(
      "OpenID Connect failed sign-in returns to the saved address when it is on the platform origin")
  void given_oidc_failed_sign_in_with_a_saved_address_on_the_platform_origin_should_return_to_it()
      throws Exception {
    MockHttpServletResponse response = oidcFailure(platformAddress());

    assertThat(response.getHeader(LOCATION)).startsWith(platformAddress() + "?error=");
  }
}

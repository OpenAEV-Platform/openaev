package io.openaev.config;

import static io.openaev.api.xtmhub.XtmHubApi.TENANT_XTMHUB_JWKS_URI;
import static io.openaev.config.security.SecurityService.REGISTRATION_ID;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.startsWithIgnoreCase;
import static org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.config.security.OpenSamlConfig;
import io.openaev.config.security.SecurityService;
import io.openaev.database.model.EventStatus;
import io.openaev.database.model.User;
import io.openaev.ratelimit.config.RateLimitConfig;
import io.openaev.ratelimit.filter.PreliminaryRateLimitFilter;
import io.openaev.ratelimit.service.RateLimitService;
import io.openaev.security.SsoRefererAuthenticationFailureHandler;
import io.openaev.security.SsoRefererAuthenticationSuccessHandler;
import io.openaev.security.TokenAuthenticationFilter;
import io.openaev.service.UserMappingService;
import io.openaev.service.user_events.UserEventService;
import io.openaev.utils.RequestUtils;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
@Slf4j
public class AppSecurityConfig {

  private static final String TENANT_AGENT_URI = "/api/tenants/*/agent/**";
  private static final String TENANT_IMPLANT_URI = "/api/tenants/*/implant/**";
  private static final String TENANT_PLAYER_URI = "/api/tenants/*/player/**";
  private static final String BEARER_PREFIX = "Bearer ";
  private static final Set<String> USER_INFO_SCOPES =
      Set.of(OidcScopes.PROFILE, OidcScopes.EMAIL, OidcScopes.ADDRESS, OidcScopes.PHONE);

  private final OpenAEVConfig openAEVConfig;
  private final OpenSamlConfig openSamlConfig;
  private final SecurityService securityService;
  private final UserEventService userEventService;
  private final UserMappingService userMappingService;
  private final RateLimitService rateLimitService;
  private final RateLimitConfig rateLimitConfig;
  private final SessionManager sessionManager;
  private final RequestUtils requestUtils;

  private final Optional<AuditLogger> auditLogger;

  @Resource protected ObjectMapper mapper;

  @Bean
  public SecurityFilterChain filterChain(
      HttpSecurity http, SessionRepository<? extends Session> sessionStore) throws Exception {
    http.addFilterBefore(tokenAuthenticationFilter(), UsernamePasswordAuthenticationFilter.class)
        .addFilterAfter(rateLimitFilter(), TokenAuthenticationFilter.class)
        .requestCache(Customizer.withDefaults())
        .requestCache(cache -> cache.requestCache(new HttpSessionRequestCache()))
        .csrf(
            csrf ->
                csrf.csrfTokenRepository(new SessionBackedCsrfTokenRepository(sessionStore))
                    .csrfTokenRequestHandler(csrfTokenRequestHandler())
                    .ignoringRequestMatchers("/api/health", "/api/login")
                    // Public phishing tracking is hit by an unauthenticated victim browser (token
                    // authenticated), so it cannot carry a CSRF token.
                    .ignoringRequestMatchers("/api/phishing/tracking/**")
                    // Benign, tenant-less public landing/tracking endpoints (token authenticated).
                    .ignoringRequestMatchers("/api/hosted/**")
                    .ignoringRequestMatchers(bearerWithoutCookiesMatcher()))
        .formLogin(AbstractHttpConfigurer::disable)
        // Spring Security defaults X-Frame-Options to DENY, which blocks the reporting
        // live-preview iframe (same-origin embed of the chrome-less render route).
        // SAMEORIGIN keeps cross-origin clickjacking protection while allowing our own frames.
        .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
        .securityContext(
            securityContext ->
                securityContext
                    .requireExplicitSave(false)
                    .securityContextRepository(bearerAwareSecurityContextRepository()))
        .authorizeHttpRequests(
            rq ->
                rq.requestMatchers("/api/health")
                    .permitAll()
                    .requestMatchers("/api/comcheck/**")
                    .permitAll()
                    // TODO multi-tenancy to delete after the multi tenancy upgrade
                    .requestMatchers("/api/player/**")
                    .permitAll()
                    .requestMatchers(TENANT_PLAYER_URI)
                    .permitAll()
                    .requestMatchers("/api/settings/public")
                    .permitAll()
                    // Public phishing tracking (pixel/click/page/submit), token-authenticated only.
                    .requestMatchers("/api/phishing/tracking/**")
                    .permitAll()
                    // Benign, tenant-less public landing/tracking + on-demand-TLS domain-check.
                    .requestMatchers("/api/hosted/**")
                    .permitAll()
                    // TODO multi-tenancy to delete after the multi tenancy upgrade
                    .requestMatchers("/api/agent/**")
                    .permitAll()
                    .requestMatchers(TENANT_AGENT_URI)
                    .permitAll()
                    // TODO multi-tenancy to delete after the multi tenancy upgrade
                    .requestMatchers("/api/implant/**")
                    .permitAll()
                    .requestMatchers(TENANT_IMPLANT_URI)
                    .permitAll()
                    .requestMatchers("/api/login")
                    .permitAll()
                    .requestMatchers("/api/url/access/**")
                    .permitAll()
                    .requestMatchers("/api/tenants/*/url/access/**")
                    .permitAll()
                    .requestMatchers("/api/reset/**")
                    .permitAll()
                    .requestMatchers("/api/me/confirm-email-change/**")
                    .permitAll()
                    .requestMatchers("/xtm/auth/jwks")
                    .permitAll()
                    .requestMatchers(TENANT_XTMHUB_JWKS_URI)
                    .permitAll()
                    .requestMatchers("/api/**")
                    .authenticated()
                    .anyRequest()
                    .permitAll())
        .logout(
            logout ->
                logout
                    // Audit Log: audit handler fires first, then Spring Security's built-in
                    // SecurityContextLogoutHandler
                    // invalidates the session and clears cookies
                    .addLogoutHandler(
                        (request, response, authentication) -> {
                          // Mark session as explicitly logged out BEFORE invalidation,
                          // so sessionDestroyed does not emit a spurious session_expired event.
                          HttpSession session = request.getSession(false);
                          if (session != null) {
                            session.setAttribute(SessionManager.EXPLICIT_LOGOUT, Boolean.TRUE);
                          }

                          auditLogger.ifPresent(
                              logger -> {
                                ThreadPoolTaskLoggerConfig.ThreadRequestContextHolder
                                        .RequestContextData
                                    rcd = null;
                                try {
                                  rcd =
                                      ThreadPoolTaskLoggerConfig.buildThreadRequestContextHolder(
                                          request, authentication);
                                } catch (Exception e) {
                                  // Never block the logout flow
                                  log.error(
                                      "Failed to prepare request context on the logout callback handler: {}",
                                      e.getMessage(),
                                      e);
                                }

                                logger.logAuthEventWithRequestContext(
                                    rcd, AuditEventScope.LOGOUT, EventStatus.SUCCESS, null, null);
                              });
                        })
                    .invalidateHttpSession(true)
                    .deleteCookies(
                        "JSESSIONID",
                        SpringSessionConfig.SESSION_COOKIE_NAME,
                        openAEVConfig.getCookieName())
                    .logoutSuccessUrl(
                        openAEVConfig.getFrontendUrl() + openAEVConfig.getLogoutSuccessUrl()));

    if (openAEVConfig.isAuthOpenidEnable()) {
      http.oauth2Login(
          login ->
              login
                  .authorizationEndpoint(
                      auth ->
                          auth.authorizationRequestResolver(
                              authorizationRequestResolver(
                                  http.getSharedObject(ClientRegistrationRepository.class))))
                  .successHandler(
                      new SsoRefererAuthenticationSuccessHandler(
                          this.auditLogger.orElse(null), this.sessionManager, this.openAEVConfig))
                  .failureHandler(
                      new SsoRefererAuthenticationFailureHandler(
                          this.userEventService,
                          this.auditLogger.orElse(null),
                          this.openAEVConfig)));
    }

    if (openAEVConfig.isAuthSaml2Enable()) {
      this.openSamlConfig.addOpenSamlConfig(http);
    }

    // Rewrite 403 code to 401
    http.exceptionHandling(
        exceptionHandling ->
            exceptionHandling.authenticationEntryPoint(
                (request, response, authException) ->
                    response.setStatus(HttpStatus.UNAUTHORIZED.value())));

    return http.build();
  }

  @Bean
  public TokenAuthenticationFilter tokenAuthenticationFilter() {
    return new TokenAuthenticationFilter();
  }

  @Bean
  public PreliminaryRateLimitFilter rateLimitFilter() {
    return new PreliminaryRateLimitFilter(rateLimitService, rateLimitConfig, requestUtils);
  }

  public User userOauth2Management(ClientRegistration clientRegistration, OAuth2User user) {
    String emailAttribute = user.getAttribute("email");
    String registrationId = clientRegistration.getRegistrationId();
    List<String> rolesFromUser = userMappingService.extractRolesFromUser(user, registrationId);
    List<String> groupsFromUser = userMappingService.extractGroupsFromUser(user, registrationId);
    if (isBlank(emailAttribute)) {
      OAuth2Error authError =
          new OAuth2Error(
              "invalid_configuration",
              "You probably need a public email in your " + registrationId + " account",
              "");
      throw new OAuth2AuthenticationException(authError);
    }
    User userLogin =
        this.securityService.userManagement(
            emailAttribute,
            registrationId,
            rolesFromUser,
            groupsFromUser,
            user.getAttribute("given_name"),
            user.getAttribute("family_name"));

    if (userLogin != null) {
      return userLogin;
    }

    OAuth2Error authError = new OAuth2Error("invalid_token", "User conversion fail", "");
    throw new OAuth2AuthenticationException(authError);
  }

  public OidcUser oidcUserManagement(ClientRegistration clientRegistration, OAuth2User user) {
    User loginUser = userOauth2Management(clientRegistration, user);
    return new OpenAEVOidcUser(loginUser);
  }

  public OAuth2User oAuth2UserManagement(ClientRegistration clientRegistration, OAuth2User user) {
    User loginUser = userOauth2Management(clientRegistration, user);
    return new OpenAEVOAuth2User(loginUser);
  }

  @Bean
  public OAuth2UserService<OidcUserRequest, OidcUser> oidcUserService() {
    OidcUserService delegate = new OidcUserService();
    delegate.setRetrieveUserInfo(AppSecurityConfig::shouldRetrieveUserInfo);
    return request ->
        oidcUserManagement(request.getClientRegistration(), delegate.loadUser(request));
  }

  // Spring Security 7 calls UserInfo whatever the granted scopes; keep the 6.x rule.
  private static boolean shouldRetrieveUserInfo(OidcUserRequest request) {
    ClientRegistration registration = request.getClientRegistration();
    if (isBlank(registration.getProviderDetails().getUserInfoEndpoint().getUri())
        || !AuthorizationGrantType.AUTHORIZATION_CODE.equals(
            registration.getAuthorizationGrantType())) {
      return false;
    }
    Set<String> grantedScopes = request.getAccessToken().getScopes();
    return grantedScopes.isEmpty() || grantedScopes.stream().anyMatch(USER_INFO_SCOPES::contains);
  }

  @Bean
  public OAuth2UserService<OAuth2UserRequest, OAuth2User> oauth2UserService() {
    DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();
    return request ->
        oAuth2UserManagement(request.getClientRegistration(), delegate.loadUser(request));
  }

  @Bean
  @ConditionalOnProperty(name = "openaev.auth-openid-enable", havingValue = "true")
  public OAuth2AuthorizationRequestResolver authorizationRequestResolver(
      ClientRegistrationRepository clientRegistrationRepository) {

    DefaultOAuth2AuthorizationRequestResolver defaultResolver =
        new DefaultOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository, DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);

    return new OAuth2AuthorizationRequestResolver() {

      @Override
      public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        return customize(defaultResolver.resolve(request));
      }

      @Override
      public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
        return customize(defaultResolver.resolve(request, registrationId));
      }

      private OAuth2AuthorizationRequest customize(
          OAuth2AuthorizationRequest authorizationRequest) {

        if (authorizationRequest == null) {
          return null;
        }

        String registrationId = (String) authorizationRequest.getAttributes().get(REGISTRATION_ID);

        String audience = securityService.getAudience(registrationId);

        if (isBlank(audience)) {
          return authorizationRequest;
        }

        return OAuth2AuthorizationRequest.from(authorizationRequest)
            .additionalParameters(params -> params.put("audience", audience))
            .build();
      }
    };
  }

  /**
   * Skip CSRF only for a bearer request that sends no cookies.
   *
   * <p>A pure API client authenticates statelessly with a bearer token and sends no cookies.
   *
   * <p>Bearer auth is stateless (bearerAwareSecurityContextRepository) so no session cookie is set.
   *
   * <p>So a standard client keeps passing on every call, not just the first (the #6343 regression).
   *
   * <p>A request that also sends cookies keeps full CSRF protection (no bearer bypass).
   */
  private RequestMatcher bearerWithoutCookiesMatcher() {
    return request -> {
      boolean hasCookies = request.getCookies() != null && request.getCookies().length > 0;
      return hasBearerToken(request) && !hasCookies;
    };
  }

  /**
   * Loads the token of a request that holds a session at once, so a session without a token gets
   * one, and its cookie, on its first request.
   */
  private static CsrfTokenRequestHandler csrfTokenRequestHandler() {
    CsrfTokenRequestAttributeHandler attributeHandler = new CsrfTokenRequestAttributeHandler();
    return (request, response, csrfToken) -> {
      attributeHandler.handle(request, response, csrfToken);
      if (request.getSession(false) != null) {
        csrfToken.get();
      }
    };
  }

  /**
   * Whether the request carries a bearer token. Single-sourced so the CSRF-skip rule and the
   * stateless-context rule can never disagree on what counts as a bearer request.
   */
  private static boolean hasBearerToken(HttpServletRequest request) {
    return startsWithIgnoreCase(request.getHeader(HttpHeaders.AUTHORIZATION), BEARER_PREFIX);
  }

  /**
   * Whether the request carries any credential {@link TokenAuthenticationFilter} authenticates
   * with: an {@code Authorization} header (bearer-prefixed or raw) or the token auth cookie.
   *
   * <p>All three forms are token authentications, never a browser login - so none of them may be
   * allowed to persist a reusable HTTP session. Before this, only the bearer-prefixed header was
   * treated as stateless; the cookie and raw-header forms fell through to the session repository,
   * so a holder of a disclosed token (e.g. the installer token behind {@code INSTALL_AGENT}, see
   * #271) could use either form once to mint a session cookie, then keep replaying that session -
   * including after the token itself was rotated, since the session never re-checks it.
   *
   * <p>A header is only a raw-token candidate when it carries no other scheme: {@link
   * TokenAuthenticationFilter} passes a non-bearer header to its plain-token extractor whole, and
   * every issued token is a bare UUID with no whitespace, so a "{@code <Scheme> <value>}" header
   * for a different scheme (e.g. a reverse proxy injecting {@code Authorization: Basic ...} in
   * front of SSO) can never match. Treating it as a token credential anyway forced every such
   * request stateless, so the browser session was never read or saved and SSO/local-login users
   * behind such a proxy were logged out right after logging in.
   */
  private static boolean hasTokenCredential(HttpServletRequest request, String tokenCookieName) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (!isBlank(header)
        && (startsWithIgnoreCase(header, BEARER_PREFIX) || !header.contains(" "))) {
      return true;
    }
    Cookie[] cookies = request.getCookies();
    return cookies != null
        && Arrays.stream(cookies).anyMatch(cookie -> tokenCookieName.equals(cookie.getName()));
  }

  /**
   * Persists the security context in the HTTP session for browser / SSO auth.
   *
   * <p>Any token-authenticated request (see {@link #hasTokenCredential}) stays stateless - no
   * session is read or created.
   *
   * <p>So a pure API client never receives a JSESSIONID to replay (#6343); SSO sessions are intact.
   */
  private SecurityContextRepository bearerAwareSecurityContextRepository() {
    return new BearerAwareSecurityContextRepository(openAEVConfig.getCookieName());
  }

  /** See {@link #bearerAwareSecurityContextRepository()}. */
  private static final class BearerAwareSecurityContextRepository
      implements SecurityContextRepository {

    private final String tokenCookieName;
    private final HttpSessionSecurityContextRepository sessionRepository =
        new HttpSessionSecurityContextRepository();
    private final RequestAttributeSecurityContextRepository statelessRepository =
        new RequestAttributeSecurityContextRepository();

    private BearerAwareSecurityContextRepository(String tokenCookieName) {
      this.tokenCookieName = tokenCookieName;
    }

    private SecurityContextRepository delegate(HttpServletRequest request) {
      return hasTokenCredential(request, tokenCookieName) ? statelessRepository : sessionRepository;
    }

    @Override
    @SuppressWarnings("deprecation")
    public SecurityContext loadContext(HttpRequestResponseHolder requestResponseHolder) {
      return delegate(requestResponseHolder.getRequest()).loadContext(requestResponseHolder);
    }

    @Override
    public DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
      return delegate(request).loadDeferredContext(request);
    }

    @Override
    public boolean containsContext(HttpServletRequest request) {
      return delegate(request).containsContext(request);
    }

    @Override
    public void saveContext(
        SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
      delegate(request).saveContext(context, request, response);
    }
  }
}

package io.openaev.config;

import static io.openaev.config.SessionManager.EXPIRY_REASON_ABSOLUTE_LIFETIME;
import static io.openaev.config.SessionManager.EXPIRY_REASON_TIMEOUT;
import static io.openaev.database.model.User.ROLE_USER;
import static io.openaev.rest.user.MeApi.ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.service.LogService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.helpers.SessionTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: with {@code openaev.session-max-lifetime} set, a session created before that duration is
 * ended whatever its recent activity: the request is answered 401, the stored row is gone and an
 * expiry event carries the reason {@code absolute_lifetime}; the cleanup job ends the sessions
 * nobody replays the same way. A younger session is served and its cookie rolls.
 *
 * <p>The sessions are stored through the session repository, which commits on its own, and carry
 * the creation time of a session created earlier: the test only controls the clock for the
 * creation. The cleanup tests run outside the test transaction so that the delete commits.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@TestPropertySource(properties = "openaev.session-max-lifetime=1h")
@DisplayName("Maximum session lifetime")
class SessionMaxLifetimeTest extends IntegrationTest {

  private static final Duration OVER_AGE = Duration.ofHours(2);
  private static final Duration UNDER_AGE = Duration.ofMinutes(10);
  private static final String STORED_USER_ID = UserFixture.getSavedUser().getId();
  private static final String PASSWORD = "password";
  private static final String OIDC = "oidc";
  private static final String SAML = "saml";

  @Autowired private MockMvc mockMvc;
  @Autowired private SessionManager sessionManager;
  @Autowired private SessionTestHelper sessionTestHelper;
  @Autowired private SpringSessionRepository springSessionRepository;
  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessionRepository;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private UserComposer userComposer;
  @MockitoSpyBean private LogService logService;

  private final List<String> storedSessionIds = new ArrayList<>();

  @BeforeEach
  void resetComposers() {
    userComposer.reset();
  }

  @AfterEach
  void deleteStoredSessions() {
    storedSessionIds.forEach(id -> repository().deleteById(id));
    storedSessionIds.clear();
  }

  @Nested
  @DisplayName("Request with a session cookie")
  class RequestWithSessionCookie {

    @ParameterizedTest(name = "{0} login")
    @ValueSource(strings = {PASSWORD, OIDC, SAML})
    @DisplayName("given a session older than the maximum, the request is refused and it is deleted")
    void given_sessionOlderThanMax_should_refuseTheRequestAndDeleteTheSession(String login)
        throws Exception {
      // Arrange
      User member = persistMember();
      String sessionId = store(authenticationOf(login, member), member.getId(), OVER_AGE);
      assertThat(storedCreationAge(sessionId)).isGreaterThan(Duration.ofHours(1));
      assertThat(storedLastAccessAge(sessionId)).isLessThan(Duration.ofMinutes(1));

      // Act
      MvcResult result = replay(sessionId);

      // Assert
      assertThat(result.getResponse().getStatus()).isEqualTo(401);
      assertThat(sessionCookiesOf(result)).noneMatch(c -> c.startsWith(cookieOf(sessionId)));
      assertThat(springSessionRepository.findBySessionId(sessionId)).isEmpty();
      verify(logService)
          .logSessionExpiredEvent(
              eq(member.getId()),
              eq(sessionId),
              anyLong(),
              eq(EXPIRY_REASON_ABSOLUTE_LIFETIME),
              any(),
              any());
    }

    @ParameterizedTest(name = "{0} login")
    @ValueSource(strings = {PASSWORD, OIDC, SAML})
    @DisplayName("given a session younger than the maximum, the request is served and rolls")
    void given_sessionYoungerThanMax_should_serveTheRequestAndRollTheCookie(String login)
        throws Exception {
      // Arrange
      User member = persistMember();
      String sessionId = store(authenticationOf(login, member), member.getId(), UNDER_AGE);

      // Act
      MvcResult result = replay(sessionId);

      // Assert
      assertThat(result.getResponse().getStatus()).isEqualTo(200);
      assertThat(sessionCookiesOf(result))
          .anyMatch(c -> c.startsWith(cookieOf(sessionId)) && c.contains("Max-Age=86400"));
      assertThat(springSessionRepository.findBySessionId(sessionId)).isPresent();
      verify(logService, never())
          .logSessionExpiredEvent(any(), eq(sessionId), anyLong(), any(), any(), any());
    }
  }

  @Nested
  @DisplayName("Logout")
  class Logout {

    @Test
    @DisplayName("given a session younger than the maximum, the logout deletes it as before")
    void given_sessionYoungerThanMax_should_deleteItOnLogout() throws Exception {
      // Arrange
      User member = persistMember();
      String sessionId = store(buildAuthenticationToken(member), member.getId(), UNDER_AGE);
      TestSecurityContextHolder.clearContext();

      // Act
      int status =
          mockMvc
              .perform(post("/logout").with(csrf()).cookie(sessionTestHelper.cookieFor(sessionId)))
              .andReturn()
              .getResponse()
              .getStatus();

      // Assert
      assertThat(status).isEqualTo(302);
      assertThat(sessionTestHelper.exists(sessionId)).isFalse();
      verify(logService, never())
          .logSessionExpiredEvent(
              any(), eq(sessionId), anyLong(), eq(EXPIRY_REASON_ABSOLUTE_LIFETIME), any(), any());
    }
  }

  @Nested
  @DisplayName("Cleanup of the stored sessions")
  class CleanupOfTheStoredSessions {

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("given sessions nobody replays, only those older than the maximum are deleted")
    void given_unvisitedSessions_should_deleteOnlyTheOnesOlderThanTheMax() {
      // Arrange
      String overAge = store(null, STORED_USER_ID, OVER_AGE);
      String overAgeWithoutUser = store(null, null, OVER_AGE);
      String underAge = store(null, STORED_USER_ID, UNDER_AGE);

      // Act
      sessionManager.cleanUpExpiredSessions();

      // Assert
      assertThat(springSessionRepository.findBySessionId(overAge)).isEmpty();
      assertThat(springSessionRepository.findBySessionId(overAgeWithoutUser)).isEmpty();
      assertThat(springSessionRepository.findBySessionId(underAge)).isPresent();
      verify(logService, atLeastOnce())
          .logSessionExpiredEvent(
              eq(STORED_USER_ID),
              eq(overAge),
              anyLong(),
              eq(EXPIRY_REASON_ABSOLUTE_LIFETIME),
              any(),
              any());
      verify(logService, never())
          .logSessionExpiredEvent(any(), eq(overAgeWithoutUser), anyLong(), any(), any(), any());
      verify(logService, never())
          .logSessionExpiredEvent(any(), eq(underAge), anyLong(), any(), any(), any());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("given sessions idle past their timeout, the reason is the inactivity timeout")
    void given_idleSessions_should_giveTheInactivityReason() {
      // Arrange
      String idle = store(null, STORED_USER_ID, UNDER_AGE);
      String idleAndOverAge = store(null, STORED_USER_ID, OVER_AGE);
      sessionTestHelper.expire(idle);
      sessionTestHelper.expire(idleAndOverAge);

      // Act
      sessionManager.cleanUpExpiredSessions();

      // Assert
      assertThat(springSessionRepository.findBySessionId(idle)).isEmpty();
      assertThat(springSessionRepository.findBySessionId(idleAndOverAge)).isEmpty();
      verify(logService, atLeastOnce())
          .logSessionExpiredEvent(
              eq(STORED_USER_ID), eq(idle), anyLong(), eq(EXPIRY_REASON_TIMEOUT), any(), any());
      verify(logService, atLeastOnce())
          .logSessionExpiredEvent(
              eq(STORED_USER_ID),
              eq(idleAndOverAge),
              anyLong(),
              eq(EXPIRY_REASON_TIMEOUT),
              any(),
              any());
      verify(logService, never())
          .logSessionExpiredEvent(
              any(),
              eq(idleAndOverAge),
              anyLong(),
              eq(EXPIRY_REASON_ABSOLUTE_LIFETIME),
              any(),
              any());
    }
  }

  private User persistMember() {
    User member =
        userComposer
            .forUser(UserFixture.getUser("Session", "Member", UUID.randomUUID() + "@example.com"))
            .persist()
            .get();
    tenantIsolationTestHelper.attachUserToTenant(member.getId(), Tenant.DEFAULT_TENANT_UUID);
    return member;
  }

  private static Authentication authenticationOf(String login, User user) {
    List<SimpleGrantedAuthority> roles = List.of(new SimpleGrantedAuthority(ROLE_USER));
    return switch (login) {
      case OIDC -> {
        OpenAEVOidcUser principal = new OpenAEVOidcUser(user);
        yield new OAuth2AuthenticationToken(principal, principal.getAuthorities(), "registration");
      }
      case SAML ->
          new Saml2Authentication(new OpenAEVSaml2User(user, roles), "saml-response", roles);
      default -> buildAuthenticationToken(user);
    };
  }

  /** The request of a browser holding only the session cookie. */
  private MvcResult replay(String sessionId) throws Exception {
    TestSecurityContextHolder.clearContext();
    entityManager.flush();
    entityManager.clear();
    return mockMvc.perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(sessionId))).andReturn();
  }

  /** The start of the Set-Cookie header that writes the cookie of the session. */
  private String cookieOf(String sessionId) {
    Cookie cookie = sessionTestHelper.cookieFor(sessionId);
    return cookie.getName() + "=" + cookie.getValue() + ";";
  }

  private static List<String> sessionCookiesOf(MvcResult result) {
    return result.getResponse().getHeaders("Set-Cookie").stream()
        .filter(cookie -> cookie.startsWith(SpringSessionConfig.SESSION_COOKIE_NAME + "="))
        .toList();
  }

  /**
   * Stores a session created {@code age} ago and used just now, with the authentication and the
   * user it is indexed by when given.
   */
  private String store(Authentication authentication, String userId, Duration age) {
    Session session;
    try (MockedStatic<Instant> instant = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
      Instant createdAt = Instant.now().minus(age);
      instant.when(Instant::now).thenReturn(createdAt);
      session = repository().createSession();
    }
    if (authentication != null) {
      SecurityContext context = SecurityContextHolder.createEmptyContext();
      context.setAuthentication(authentication);
      session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, context);
    }
    if (userId != null) {
      session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, userId);
    }
    session.setLastAccessedTime(Instant.now());
    repository().save(session);
    storedSessionIds.add(session.getId());
    return session.getId();
  }

  private Duration storedCreationAge(String sessionId) {
    long created =
        springSessionRepository.findBySessionId(sessionId).orElseThrow().getCreationTime();
    return Duration.between(Instant.ofEpochMilli(created), Instant.now());
  }

  private Duration storedLastAccessAge(String sessionId) {
    long accessed =
        springSessionRepository.findBySessionId(sessionId).orElseThrow().getLastAccessTime();
    return Duration.between(Instant.ofEpochMilli(accessed), Instant.now());
  }

  @SuppressWarnings("unchecked")
  private FindByIndexNameSessionRepository<Session> repository() {
    return (FindByIndexNameSessionRepository<Session>) sessionRepository;
  }
}

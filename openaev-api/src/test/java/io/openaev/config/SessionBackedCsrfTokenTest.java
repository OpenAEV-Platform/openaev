package io.openaev.config;

import static io.openaev.config.SessionBackedCsrfTokenRepository.CSRF_COOKIE_NAME;
import static io.openaev.config.SpringSessionConfig.SESSION_COOKIE_NAME;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.user.MeApi.ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.User;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.database.repository.SpringSessionRepository.ExpiredSession;
import io.openaev.database.repository.TokenRepository;
import io.openaev.rest.user.form.login.LoginUserInput;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.helpers.SessionTestHelper;
import jakarta.servlet.http.Cookie;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.support.WebTestUtils;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("The CSRF token is held by the session")
class SessionBackedCsrfTokenTest extends IntegrationTest {

  static final String SEARCH_URI = SCENARIO_URI + "/search";
  private static final String RESET_URI = "/api/reset";
  private static final String PUBLIC_SETTINGS_URI = "/api/settings/public";
  private static final String LOGIN_URI = "/api/login";
  private static final String LOGOUT_URI = "/logout";
  static final String CSRF_HEADER_NAME = "X-XSRF-TOKEN";
  private static final String SELF_MADE_TOKEN = "self-made-token";
  static final String SEARCH_BODY = asJsonString(PaginationFixture.getDefault().build());
  private static final String RESET_BODY = asJsonString(UserFixture.getResetUserInput());
  private static final int REFUSED_WRITES = 3;

  @Autowired private MockMvc mvc;
  @Autowired private TokenRepository tokenRepository;
  @Autowired private SessionTestHelper sessionTestHelper;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private SessionRepository<? extends Session> sessionStore;
  @Autowired private SpringSessionRepository springSessionRepository;

  @Value("${openaev.admin.email}")
  private String adminEmail;

  @Value("${openaev.admin.password}")
  private String adminPassword;

  @Value("${openaev.admin.token}")
  private String adminToken;

  @BeforeEach
  void restoreSessionBackedRepository() {
    restoreSessionBackedRepository(webApplicationContext, sessionStore);
  }

  // A test that sends `.with(csrf())` swaps the repository of the shared CSRF filter for its own.
  static void restoreSessionBackedRepository(
      WebApplicationContext context, SessionRepository<? extends Session> sessionStore) {
    MockHttpServletRequest request =
        new MockHttpServletRequest(context.getServletContext(), "POST", SEARCH_URI);
    if (!(WebTestUtils.getCsrfTokenRepository(request)
        instanceof SessionBackedCsrfTokenRepository)) {
      WebTestUtils.setCsrfTokenRepository(
          request, new SessionBackedCsrfTokenRepository(sessionStore));
    }
  }

  private Cookie adminSessionCookie() {
    User admin = tokenRepository.findByValue(adminToken).orElseThrow().getUser();
    return sessionTestHelper.cookieFor(
        sessionTestHelper.createAuthenticatedSession(
            buildAuthenticationToken(admin), admin.getId()));
  }

  private ResultActions search(Cookie sessionCookie, String cookieToken, String headerToken)
      throws Exception {
    return write(SEARCH_URI, SEARCH_BODY, sessionCookie, cookieToken, headerToken);
  }

  private ResultActions write(
      String uri, String body, Cookie authCookie, String cookieToken, String headerToken)
      throws Exception {
    var request = post(uri).contentType(MediaType.APPLICATION_JSON).content(body);
    if (authCookie != null) {
      request.cookie(authCookie);
    }
    if (cookieToken != null) {
      request.cookie(new Cookie(CSRF_COOKIE_NAME, cookieToken));
    }
    if (headerToken != null) {
      request.header(CSRF_HEADER_NAME, headerToken);
    }
    return mvc.perform(request);
  }

  private MockHttpServletResponse readMe(Cookie... cookies) throws Exception {
    return mvc.perform(get(ME_URI).cookie(cookies)).andReturn().getResponse();
  }

  private static String issuedToken(MockHttpServletResponse response) {
    Cookie issued = response.getCookie(CSRF_COOKIE_NAME);
    return issued == null ? null : issued.getValue();
  }

  private Set<String> storedSessionIds() {
    // Every stored session, anonymous ones included: each expires before the end of time.
    return springSessionRepository.findExpired(SPRING_SECURITY_CONTEXT_KEY, Long.MAX_VALUE).stream()
        .map(ExpiredSession::getSessionId)
        .collect(Collectors.toSet());
  }

  private String tokenIssuedOn(Cookie sessionCookie) throws Exception {
    String issued = issuedToken(readMe(sessionCookie));
    assertThat(issued).isNotNull();
    return issued;
  }

  @Nested
  @DisplayName("A write that carries a session cookie")
  class WithSessionCookie {

    @Test
    @DisplayName("given_selfMadeEqualPair_should_beRefused")
    void given_selfMadeEqualPair_should_beRefused() throws Exception {
      // Arrange
      Cookie session = adminSessionCookie();

      // Act
      ResultActions response = search(session, SELF_MADE_TOKEN, SELF_MADE_TOKEN);

      // Assert
      response.andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given_tokenIssuedByServer_should_beAccepted")
    void given_tokenIssuedByServer_should_beAccepted() throws Exception {
      // Arrange: a session that holds no token yet
      Cookie session = adminSessionCookie();
      String issued = tokenIssuedOn(session);

      // Act
      ResultActions response = search(session, issued, issued);

      // Assert
      response.andExpect(status().isOk());
    }

    @Test
    @DisplayName("given_firstWriteOfASessionWithoutToken_should_issueTokenOnTheRefusal")
    void given_firstWriteOfASessionWithoutToken_should_issueTokenOnTheRefusal() throws Exception {
      // Arrange
      Cookie session = adminSessionCookie();

      // Act
      ResultActions refusal = search(session, null, null);
      String issued = issuedToken(refusal.andReturn().getResponse());
      ResultActions retry = search(session, issued, issued);

      // Assert
      refusal.andExpect(status().isForbidden());
      assertThat(issued).isNotNull();
      retry.andExpect(status().isOk());
    }

    @Test
    @DisplayName("given_tokenOfAnotherSession_should_beRefused")
    void given_tokenOfAnotherSession_should_beRefused() throws Exception {
      // Arrange
      String tokenOfA = tokenIssuedOn(adminSessionCookie());
      Cookie sessionB = adminSessionCookie();
      String tokenOfB = tokenIssuedOn(sessionB);

      // Act
      ResultActions withTokenOfA = search(sessionB, tokenOfA, tokenOfA);

      // Assert
      assertThat(tokenOfA).isNotEqualTo(tokenOfB);
      withTokenOfA.andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given_cookieMissing_should_sendTheTokenOfTheSessionOnlyThen")
    void given_cookieMissing_should_sendTheTokenOfTheSessionOnlyThen() throws Exception {
      // Arrange
      Cookie session = adminSessionCookie();
      String issued = tokenIssuedOn(session);

      // Act
      String reissued = issuedToken(readMe(session));
      MockHttpServletResponse withCookie = readMe(session, new Cookie(CSRF_COOKIE_NAME, issued));

      // Assert
      assertThat(reissued).isEqualTo(issued);
      assertThat(withCookie.getCookie(CSRF_COOKIE_NAME)).isNull();
    }

    @Test
    @DisplayName("given_tokenOfTheSessionBeforeLogin_should_beRefusedAfterLogin")
    void given_tokenOfTheSessionBeforeLogin_should_beRefusedAfterLogin() throws Exception {
      // Arrange: an anonymous session holding a token, then a login on it
      Cookie anonymous = sessionTestHelper.cookieFor(sessionTestHelper.createSession());
      String beforeLogin = tokenIssuedOn(anonymous);
      LoginUserInput login =
          UserFixture.getDefault().login(adminEmail).password(adminPassword).build();
      Cookie loggedIn =
          mvc.perform(
                  post(LOGIN_URI)
                      .cookie(anonymous)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(login)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getCookie(SESSION_COOKIE_NAME);
      assertThat(loggedIn).isNotNull();
      String afterLogin = tokenIssuedOn(loggedIn);

      // Act
      ResultActions withTokenBeforeLogin = search(loggedIn, beforeLogin, beforeLogin);
      ResultActions withTokenAfterLogin = search(loggedIn, afterLogin, afterLogin);

      // Assert
      assertThat(afterLogin).isNotEqualTo(beforeLogin);
      withTokenBeforeLogin.andExpect(status().isForbidden());
      withTokenAfterLogin.andExpect(status().isOk());
    }

    @Test
    @DisplayName("given_loggedOutSession_should_refuseAWrite")
    void given_loggedOutSession_should_refuseAWrite() throws Exception {
      // Arrange
      Cookie session = adminSessionCookie();
      String issued = tokenIssuedOn(session);
      mvc.perform(
              post(LOGOUT_URI)
                  .cookie(session, new Cookie(CSRF_COOKIE_NAME, issued))
                  .header(CSRF_HEADER_NAME, issued))
          .andExpect(status().is3xxRedirection());

      // Act
      ResultActions response = search(session, issued, issued);

      // Assert
      response.andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("given_tokenCookieAndSessionCookie_should_checkTheCsrfToken")
    void given_tokenCookieAndSessionCookie_should_checkTheCsrfToken() throws Exception {
      // Arrange
      Cookie session = adminSessionCookie();

      // Act
      ResultActions response =
          mvc.perform(
              post(SEARCH_URI)
                  .cookie(session, new Cookie(openAEVConfig.getCookieName(), adminToken))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(SEARCH_BODY));

      // Assert
      response.andExpect(status().isForbidden());
    }
  }

  @Nested
  @DisplayName("A request that carries no session cookie")
  class WithoutSessionCookie {

    static Stream<Arguments> writesWithoutSessionCookie() {
      return Stream.of(
          Arguments.of("public write without cookies", RESET_URI, RESET_BODY, false),
          Arguments.of("write with the token cookie only", SEARCH_URI, SEARCH_BODY, true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("writesWithoutSessionCookie")
    @DisplayName("given_writeWithoutSessionCookie_should_beRefusedWithoutCreatingASession")
    void given_writeWithoutSessionCookie_should_beRefusedWithoutCreatingASession(
        String flow, String uri, String body, boolean withTokenCookie) throws Exception {
      // Arrange
      String existing = sessionTestHelper.createSession();
      Set<String> before = storedSessionIds();
      var write = post(uri).contentType(MediaType.APPLICATION_JSON).content(body);
      if (withTokenCookie) {
        write.cookie(new Cookie(openAEVConfig.getCookieName(), adminToken));
      }

      // Act
      MockHttpServletResponse[] refusals = new MockHttpServletResponse[REFUSED_WRITES];
      for (int i = 0; i < REFUSED_WRITES; i++) {
        refusals[i] = mvc.perform(write).andReturn().getResponse();
      }
      Set<String> after = storedSessionIds();

      // Assert
      assertThat(refusals).extracting(MockHttpServletResponse::getStatus).containsOnly(403);
      assertThat(refusals)
          .allSatisfy(
              refusal -> {
                assertThat(refusal.getCookie(SESSION_COOKIE_NAME)).isNull();
                assertThat(refusal.getCookie(CSRF_COOKIE_NAME)).isNull();
              });
      assertThat(before).contains(existing);
      assertThat(after).isEqualTo(before);
    }

    @Test
    @DisplayName("given_publicRead_should_createNoSession")
    void given_publicRead_should_createNoSession() throws Exception {
      // Act
      ResultActions response = mvc.perform(get(PUBLIC_SETTINGS_URI));

      // Assert
      MockHttpServletResponse read = response.andExpect(status().isOk()).andReturn().getResponse();
      assertThat(read.getCookie(SESSION_COOKIE_NAME)).isNull();
      assertThat(read.getCookie(CSRF_COOKIE_NAME)).isNull();
    }

    @Test
    @DisplayName("given_anonymousSessionOfTheFirstRead_should_writeWithTheIssuedToken")
    void given_anonymousSessionOfTheFirstRead_should_writeWithTheIssuedToken() throws Exception {
      // Arrange: the first read of a browser, refused for lack of a login, opens its session
      Cookie session =
          mvc.perform(get(ME_URI)).andReturn().getResponse().getCookie(SESSION_COOKIE_NAME);
      assertThat(session).isNotNull();
      String token = tokenIssuedOn(session);

      // Act
      ResultActions response = write(RESET_URI, RESET_BODY, session, token, token);

      // Assert
      response.andExpect(status().isOk());
    }
  }
}

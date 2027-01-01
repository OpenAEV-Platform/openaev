package io.openaev.config;

import static io.openaev.config.SessionBackedCsrfTokenRepository.CSRF_COOKIE_NAME;
import static io.openaev.config.SessionBackedCsrfTokenTest.CSRF_HEADER_NAME;
import static io.openaev.config.SessionBackedCsrfTokenTest.SEARCH_BODY;
import static io.openaev.config.SessionBackedCsrfTokenTest.SEARCH_URI;
import static io.openaev.rest.user.MeApi.ME_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.User;
import io.openaev.database.repository.TokenRepository;
import io.openaev.utils.helpers.SessionTestHelper;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Parallel requests of one session share its CSRF token")
class SessionBackedCsrfTokenParallelTest extends IntegrationTest {

  private static final int PARALLEL_REQUESTS = 8;

  @Autowired private MockMvc mvc;
  @Autowired private TokenRepository tokenRepository;
  @Autowired private SessionTestHelper sessionTestHelper;
  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private SessionRepository<? extends Session> sessionStore;

  @Value("${openaev.admin.token}")
  private String adminToken;

  @BeforeEach
  void restoreSessionBackedRepository() {
    SessionBackedCsrfTokenTest.restoreSessionBackedRepository(webApplicationContext, sessionStore);
  }

  private RequestBuilder firstRequest(int index, Cookie session) {
    return index % 2 == 0
        ? get(ME_URI).cookie(session)
        : post(SEARCH_URI)
            .cookie(session)
            .contentType(MediaType.APPLICATION_JSON)
            .content(SEARCH_BODY);
  }

  // The id change of a login, through the session store.
  private static <S extends Session> String changeSessionId(
      SessionRepository<S> store, String sessionId) {
    S stored = store.findById(sessionId);
    String changed = stored.changeSessionId();
    store.save(stored);
    return changed;
  }

  @Nested
  @DisplayName("A stored session that holds no token for its id yet")
  class SessionWithoutToken {

    static Stream<Arguments> sessions() {
      return Stream.of(
          Arguments.of("session that never held a token", false),
          Arguments.of("session whose id changed after it got a token", true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sessions")
    // The requests run on their own threads and read what the others commit.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("given_parallelFirstRequests_should_answerAndIssueOneToken")
    void given_parallelFirstRequests_should_answerAndIssueOneToken(
        String flow, boolean idChangedAfterToken) throws Exception {
      // Arrange
      User admin = tokenRepository.findByValue(adminToken).orElseThrow().getUser();
      String sessionId =
          sessionTestHelper.createAuthenticatedSession(
              buildAuthenticationToken(admin), admin.getId());
      if (idChangedAfterToken) {
        MockHttpServletResponse read =
            mvc.perform(get(ME_URI).cookie(sessionTestHelper.cookieFor(sessionId)))
                .andReturn()
                .getResponse();
        assertThat(read.getCookie(CSRF_COOKIE_NAME)).isNotNull();
        sessionId = changeSessionId(sessionStore, sessionId);
      }
      Cookie session = sessionTestHelper.cookieFor(sessionId);
      CountDownLatch start = new CountDownLatch(1);
      List<MockHttpServletResponse> responses = new ArrayList<>();
      List<String> errors = new ArrayList<>();

      // Act
      try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_REQUESTS)) {
        List<Future<MockHttpServletResponse>> pending = new ArrayList<>();
        for (int i = 0; i < PARALLEL_REQUESTS; i++) {
          RequestBuilder request = firstRequest(i, session);
          pending.add(
              pool.submit(
                  () -> {
                    start.await();
                    return mvc.perform(request).andReturn().getResponse();
                  }));
        }
        start.countDown();
        for (Future<MockHttpServletResponse> each : pending) {
          try {
            responses.add(each.get());
          } catch (ExecutionException e) {
            errors.add(String.valueOf(e.getCause()));
          }
        }
      }
      List<String> issued =
          responses.stream()
              .map(response -> response.getCookie(CSRF_COOKIE_NAME))
              .map(cookie -> cookie == null ? null : cookie.getValue())
              .toList();
      String token = issued.isEmpty() ? null : issued.getFirst();
      MockHttpServletResponse write =
          mvc.perform(
                  post(SEARCH_URI)
                      .cookie(session, new Cookie(CSRF_COOKIE_NAME, String.valueOf(token)))
                      .header(CSRF_HEADER_NAME, String.valueOf(token))
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(SEARCH_BODY))
              .andReturn()
              .getResponse();

      // Assert
      assertThat(errors).isEmpty();
      assertThat(responses)
          .extracting(MockHttpServletResponse::getStatus)
          .allMatch(status -> status < 500);
      assertThat(token).isNotNull();
      assertThat(issued).hasSize(PARALLEL_REQUESTS).containsOnly(token);
      assertThat(write.getStatus()).isEqualTo(200);
    }
  }
}

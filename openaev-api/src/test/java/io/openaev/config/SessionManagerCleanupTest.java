package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import io.openaev.IntegrationTest;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.service.LogService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Rule: the cleanup emits an event for every expired session with the client context stored in it,
 * then deletes the expired rows and only those, in the transaction of the job. The sessions are
 * stored through the session repository, which commits on its own: the test runs outside a
 * transaction so that the delete commits as well. The scheduled run of the same job may clean the
 * rows first, so the events are verified at least once.
 */
@TestInstance(PER_CLASS)
@DisplayName("SessionManager cleanup of the stored sessions")
class SessionManagerCleanupTest extends IntegrationTest {

  @Autowired private SessionManager sessionManager;
  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessionRepository;
  @Autowired private SpringSessionRepository springSessionRepository;
  @MockitoSpyBean private LogService logService;

  @Nested
  @DisplayName("Cleanup run")
  class CleanupRun {

    @Test
    @DisplayName("given expired and live sessions, only the expired get an event and are deleted")
    void given_expiredAndLiveSessions_should_logEventsAndDeleteOnlyTheExpired() {
      // Arrange
      Instant twoHoursAgo = Instant.now().minus(Duration.ofHours(2));
      String expiredWithContext =
          store(
              "cleanup-user-a",
              twoHoursAgo,
              new SessionManager.AuthSessionContext("10.0.0.1", "ua"));
      String expiredWithoutContext = store("cleanup-user-b", twoHoursAgo, null);
      String live = store("cleanup-user-c", Instant.now(), null);

      try {
        // Act
        sessionManager.cleanUpExpiredSessions();

        // Assert
        verify(logService, atLeastOnce())
            .logSessionExpiredEvent(
                eq("cleanup-user-a"),
                eq(expiredWithContext),
                anyLong(),
                eq("inactivity_timeout"),
                eq("10.0.0.1"),
                eq("ua"));
        verify(logService, atLeastOnce())
            .logSessionExpiredEvent(
                eq("cleanup-user-b"),
                eq(expiredWithoutContext),
                anyLong(),
                eq("inactivity_timeout"),
                isNull(),
                isNull());
        assertThat(springSessionRepository.findBySessionId(expiredWithContext)).isEmpty();
        assertThat(springSessionRepository.findBySessionId(expiredWithoutContext)).isEmpty();
        assertThat(springSessionRepository.findBySessionId(live)).isPresent();
      } finally {
        sessionRepository.deleteById(live);
      }
    }
  }

  /** Stores a session of the user last used at the given instant, with 30 minutes of idling. */
  @SuppressWarnings("unchecked")
  private String store(
      String userId, Instant lastAccess, SessionManager.AuthSessionContext context) {
    FindByIndexNameSessionRepository<Session> repository =
        (FindByIndexNameSessionRepository<Session>) sessionRepository;
    Session session = repository.createSession();
    session.setMaxInactiveInterval(Duration.ofMinutes(30));
    session.setLastAccessedTime(lastAccess);
    session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, userId);
    if (context != null) {
      session.setAttribute(SessionManager.AUTH_SESSION_CONTEXT, context);
    }
    repository.save(session);
    return session.getId();
  }
}

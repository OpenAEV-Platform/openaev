package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.config.SessionManager.SessionInfo;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.database.repository.SpringSessionRepository.SessionRow;
import io.openaev.service.LogService;
import io.openaev.service.settings.SettingService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;
import org.springframework.session.Session;

@ExtendWith(MockitoExtension.class)
@DisplayName("SessionManager - reference of a session")
class SessionManagerReferenceTest {

  @Mock private LogService logService;
  @Mock private SettingService settingService;
  @Mock private JdbcTemplate jdbcTemplate;
  @Mock private FindByIndexNameSessionRepository<Session> sessionRepository;

  private SessionManager sessionManager;
  private SessionInfo sessionOfMember;
  private SessionInfo sessionOfOther;

  @BeforeEach
  void setUp() {
    sessionManager =
        new SessionManager(
            sessionRepository,
            logService,
            settingService,
            jdbcTemplate,
            new SpringSessionRepository(jdbcTemplate));
    sessionOfMember = info("member");
    sessionOfOther = info("other");
  }

  private static SessionInfo info(String userId) {
    Instant now = Instant.now();
    return new SessionInfo(
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        userId,
        now,
        now,
        now.plusSeconds(60));
  }

  /**
   * Answers the lookup by reference as the table does: the first argument is matched on the
   * reference column only, the last one is the instant the expiry time must lie after, and an array
   * between them (tenant scope) is matched on the owner.
   */
  @SuppressWarnings("unchecked")
  private void stored(SessionInfo... sessions) {
    when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
        .thenAnswer(
            invocation -> {
              Object[] args =
                  Arrays.copyOfRange(
                      invocation.getArguments(), 2, invocation.getArguments().length);
              String reference = (String) args[0];
              List<Object> owners =
                  args.length == 3 ? Arrays.asList((Object[]) args[1]) : List.of();
              long instant = (Long) args[args.length - 1];
              List<SessionRow> found = new ArrayList<>();
              for (SessionInfo session : sessions) {
                boolean inScope = owners.isEmpty() || owners.contains(session.userId());
                boolean live = session.expiresAt().toEpochMilli() > instant;
                if (session.reference().equals(reference) && inScope && live) {
                  found.add(
                      new SessionRow(
                          session.sessionId(),
                          session.reference(),
                          session.userId(),
                          session.createdAt(),
                          session.lastAccessAt(),
                          session.expiresAt()));
                }
              }
              return found;
            });
  }

  @Test
  @DisplayName("given a session, the reference is neither the identifier nor contains it")
  void given_aSession_should_haveAReferenceThatIsNotTheIdentifier() {
    assertThat(sessionOfMember.reference())
        .isNotEqualTo(sessionOfMember.sessionId())
        .doesNotContain(sessionOfMember.sessionId());
    assertThat(sessionOfMember.reference()).isNotEqualTo(sessionOfOther.reference());
  }

  @Test
  @DisplayName(
      "given a reference, one lookup on the reference column is made, not on the identifier")
  void given_reference_should_makeOneLookupOnTheReferenceColumn() {
    stored(sessionOfMember);

    sessionManager.findSessionByReference(sessionOfMember.reference());
    sessionManager.findSessionByReference(List.of("member", "other"), sessionOfMember.reference());

    ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
    verify(jdbcTemplate, times(2)).query(sql.capture(), any(RowMapper.class), any(Object[].class));
    assertThat(sql.getAllValues())
        .allSatisfy(
            query ->
                assertThat(query).contains("primary_id = ?").doesNotContain("WHERE session_id"));
    assertThat(sql.getAllValues().get(1)).contains("principal_name = ANY(?)");
  }

  @Test
  @DisplayName("given a reference, the lookups keep only rows whose expiry time lies in the future")
  void given_reference_should_lookUpLiveRowsOnly() {
    stored(sessionOfMember);

    sessionManager.findSessionByReference(sessionOfMember.reference());
    sessionManager.findSessionByReference(List.of("member", "other"), sessionOfMember.reference());

    ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
    verify(jdbcTemplate, times(2)).query(sql.capture(), any(RowMapper.class), any(Object[].class));
    assertThat(sql.getAllValues())
        .allSatisfy(query -> assertThat(query).contains("expiry_time > ?"));
  }

  @Test
  @DisplayName("given a session already expired, no session is found by its reference")
  void given_expiredSession_should_findNothingByReference() {
    SessionInfo expired = expired("member");
    stored(expired, sessionOfMember);

    assertThat(sessionManager.findSessionByReference(expired.reference())).isEmpty();
    assertThat(sessionManager.findSessionByReference(List.of("member"), expired.reference()))
        .isEmpty();
    assertThat(sessionManager.invalidateSessionByReference(expired.reference())).isFalse();
    assertThat(sessionManager.invalidateSessionByReference(List.of("member"), expired.reference()))
        .isFalse();
    verify(sessionRepository, never()).findById(anyString());
  }

  @Test
  @DisplayName("control: a session still live is found by its reference")
  void given_liveSession_should_findItByReference() {
    stored(expired("member"), sessionOfMember);

    assertThat(sessionManager.findSessionByReference(sessionOfMember.reference()))
        .contains(sessionOfMember);
  }

  private static SessionInfo expired(String userId) {
    Instant now = Instant.now();
    return new SessionInfo(
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        userId,
        now.minusSeconds(120),
        now.minusSeconds(120),
        now.minusSeconds(60));
  }

  @Test
  @DisplayName("given the identifier, no session is found by it")
  void given_theIdentifier_should_findNothing() {
    stored(sessionOfMember, sessionOfOther);

    assertThat(sessionManager.findSessionByReference(sessionOfMember.sessionId())).isEmpty();
    assertThat(
            sessionManager.findSessionByReference(List.of("member"), sessionOfMember.sessionId()))
        .isEmpty();
  }

  @Test
  @DisplayName("given a blank or null reference, or no user, nothing is looked up")
  void given_blankNullReferenceOrNoUser_should_lookNothingUp() {
    for (String value : new String[] {null, "", "  "}) {
      assertThat(sessionManager.findSessionByReference(value)).isEmpty();
      assertThat(sessionManager.findSessionByReference(List.of("member"), value)).isEmpty();
    }
    assertThat(sessionManager.findSessionByReference(List.of(), sessionOfMember.reference()))
        .isEmpty();
    assertThat(sessionManager.findSessionByReference(null, sessionOfMember.reference())).isEmpty();

    verifyNoInteractions(jdbcTemplate);
  }

  @Test
  @DisplayName("given an unknown reference, nothing is found")
  void given_unknownReference_should_findNothing() {
    stored(sessionOfMember);

    assertThat(sessionManager.findSessionByReference("unknown")).isEmpty();
    assertThat(sessionManager.findSessionByReference(List.of("member"), "unknown")).isEmpty();
  }

  @Test
  @DisplayName("given a reference, the platform scope finds the session of any user")
  void given_reference_should_resolveInThePlatformScope() {
    stored(sessionOfMember, sessionOfOther);

    assertThat(sessionManager.findSessionByReference(sessionOfOther.reference()))
        .contains(sessionOfOther);
  }

  @Test
  @DisplayName("given a reference of another scope, the tenant scope finds nothing")
  void given_referenceOutsideTheScope_should_findNothing() {
    stored(sessionOfMember, sessionOfOther);

    assertThat(sessionManager.findSessionByReference(List.of("member"), sessionOfOther.reference()))
        .isEmpty();
    assertThat(
            sessionManager.findSessionByReference(List.of("member"), sessionOfMember.reference()))
        .contains(sessionOfMember);
  }

  @Test
  @DisplayName("given a reference in scope, its session is killed by its identifier")
  void given_referenceInScope_should_killTheSession() {
    stored(sessionOfMember, sessionOfOther);
    when(sessionRepository.findById(sessionOfMember.sessionId()))
        .thenReturn(new MapSession(sessionOfMember.sessionId()));

    assertThat(
            sessionManager.invalidateSessionByReference(
                List.of("member"), sessionOfMember.reference()))
        .isTrue();

    verify(sessionRepository).deleteById(sessionOfMember.sessionId());
  }

  @Test
  @DisplayName("given a reference in the platform scope, its session is killed")
  void given_referenceOnPlatform_should_killTheSession() {
    stored(sessionOfMember, sessionOfOther);
    when(sessionRepository.findById(sessionOfOther.sessionId()))
        .thenReturn(new MapSession(sessionOfOther.sessionId()));

    assertThat(sessionManager.invalidateSessionByReference(sessionOfOther.reference())).isTrue();

    verify(sessionRepository).deleteById(sessionOfOther.sessionId());
  }

  @Test
  @DisplayName("given the identifier or a reference outside the scope, nothing is killed")
  void given_identifierOrOutOfScopeReference_should_killNothing() {
    stored(sessionOfMember, sessionOfOther);

    assertThat(
            sessionManager.invalidateSessionByReference(
                List.of("member"), sessionOfMember.sessionId()))
        .isFalse();
    assertThat(
            sessionManager.invalidateSessionByReference(
                List.of("member"), sessionOfOther.reference()))
        .isFalse();
    assertThat(sessionManager.invalidateSessionByReference(sessionOfOther.sessionId())).isFalse();

    verify(sessionRepository, never()).deleteById(anyString());
  }
}

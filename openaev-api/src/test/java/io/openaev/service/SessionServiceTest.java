package io.openaev.service;

import static io.openaev.service.UserService.USER_IDS_PER_QUERY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.config.SessionManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.SpringSession;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.service.SessionService.SessionsWithOwners;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * The rules that need no table: a blank or null reference, or a scope with no user, reads nothing
 * and kills nothing; a scope larger than one query takes is listed by several queries. Mocks, as
 * crossing the bound of one query takes more users than a test seeds. The rules against the table
 * are covered on PostgreSQL by the {@code Session*ReferenceApiTest} classes and {@code
 * SessionApiTest}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("SessionService - rules that need no table")
class SessionServiceTest {

  private static final TxCtx SCOPE = TxCtx.forTenant("tenant-a");

  @Mock private SpringSessionRepository springSessionRepository;
  @Mock private SessionManager sessionManager;
  @Mock private UserService userService;
  @InjectMocks private SessionService sessionService;

  @BeforeEach
  void setUp() {
    lenient().when(userService.findUserIdsInTenants(any())).thenReturn(List.of("member"));
  }

  @Nested
  @DisplayName("Nothing to look up")
  class NothingToLookUp {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    @DisplayName("given a blank or null reference, nothing is looked up or killed")
    void given_blankOrNullReference_should_lookNothingUp(String reference) {
      // Act
      boolean killedInTenant = sessionService.killTenantSession(SCOPE, reference);
      boolean killedInPlatform = sessionService.killPlatformSession(reference);

      // Assert
      assertThat(killedInTenant).isFalse();
      assertThat(killedInPlatform).isFalse();
      verifyNoInteractions(springSessionRepository, sessionManager);
    }

    @Test
    @DisplayName("given a scope with no user, nothing is listed, looked up or killed")
    void given_scopeWithNoUser_should_lookNothingUp() {
      // Arrange
      TxCtx noScope = TxCtx.missing();
      when(userService.findUserIdsInTenants(Set.of())).thenReturn(List.of());

      // Act
      SessionsWithOwners listed = sessionService.listTenantSessions(noScope);
      SessionsWithOwners listedOfUser = sessionService.listTenantUserSessions(noScope, "member");
      boolean killed = sessionService.killTenantSession(noScope, "reference");
      boolean killedOfUser = sessionService.killTenantUserSessions(noScope, "member");

      // Assert
      assertThat(listed.sessions()).isEmpty();
      assertThat(listedOfUser.sessions()).isEmpty();
      assertThat(killed).isFalse();
      assertThat(killedOfUser).isFalse();
      verifyNoInteractions(springSessionRepository, sessionManager);
    }
  }

  @Nested
  @DisplayName("Tenant listing larger than one query")
  class TenantListingLargerThanOneQuery {

    @Test
    @DisplayName(
        "given more users than one query takes, the tenant listing merges every query, most"
            + " recent first")
    void given_moreUsersThanOneQueryTakes_should_listTheSessionsOfEveryQuery() {
      // Arrange
      List<String> userIds =
          Stream.generate(() -> UUID.randomUUID().toString())
              .limit(USER_IDS_PER_QUERY + 1)
              .toList();
      when(userService.findUserIdsInTenants(any())).thenReturn(userIds);
      SpringSession oldest = sessionCreatedAt(100);
      SpringSession middle = sessionCreatedAt(200);
      SpringSession newest = sessionCreatedAt(300);
      when(springSessionRepository.findLiveOfUsers(
              eq(userIds.subList(0, USER_IDS_PER_QUERY)), anyLong()))
          .thenReturn(List.of(middle, oldest));
      when(springSessionRepository.findLiveOfUsers(
              eq(List.of(userIds.get(USER_IDS_PER_QUERY))), anyLong()))
          .thenReturn(List.of(newest));

      // Act
      SessionsWithOwners listed = sessionService.listTenantSessions(SCOPE);

      // Assert
      assertThat(listed.sessions()).containsExactly(newest, middle, oldest);
    }
  }

  private static SpringSession sessionCreatedAt(long creationTime) {
    SpringSession session = mock(SpringSession.class);
    when(session.getCreationTime()).thenReturn(creationTime);
    return session;
  }
}

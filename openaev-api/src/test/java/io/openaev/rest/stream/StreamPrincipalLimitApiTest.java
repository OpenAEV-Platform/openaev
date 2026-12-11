package io.openaev.rest.stream;

import static io.openaev.rest.stream.StreamApi.STREAM_URI;
import static io.openaev.rest.stream.StreamApi.TENANT_STREAM_URI;
import static io.openaev.rest.stream.StreamTokenClients.canTake;
import static io.openaev.rest.stream.StreamTokenClients.readUntilPing;
import static io.openaev.rest.stream.StreamTokenClients.waitFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.rest.stream.StreamTokenClients.Account;
import io.openaev.rest.stream.StreamTokenClients.Open;
import io.openaev.service.PermissionService;
import io.openaev.service.StreamPermits;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import io.openaev.service.exception.TooManyStreamsException;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.composers.TokenComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/**
 * The streams one account holds, opened by an API token client that holds no cookie. Not
 * {@code @Transactional}: the server threads read committed rows, so the accounts are removed after
 * the tests.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Streams of an account opened by a token client")
class StreamPrincipalLimitApiTest extends IntegrationTest {

  private static final int LIMIT = StreamPermits.DEFAULT_MAX_PER_PRINCIPAL;
  // With a single permit, the next acquire tells whether the account's permit is held.
  private static final int ONE_PERMIT = 1;
  private static final String DEFAULT_TENANT_URI =
      TENANT_STREAM_URI.replace("{tenantId}", Tenant.DEFAULT_TENANT_UUID);

  static List<String> routes() {
    return List.of(STREAM_URI, DEFAULT_TENANT_URI);
  }

  @Autowired private UserService userService;
  @Autowired private UserComposer userComposer;
  @Autowired private TokenComposer tokenComposer;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private StreamPermits permits;
  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessionRepository;

  @LocalServerPort private int port;

  private StreamTokenClients clients;
  private List<Open> opened;
  private Account member;

  @BeforeAll
  void tokenClientsOnTheServerPort() {
    clients = new StreamTokenClients(port, userService, userComposer, tokenComposer);
    opened = clients.opened();
  }

  @BeforeEach
  void aMemberOfTheDefaultTenantAndNoStreamYet() {
    userComposer.reset();
    tokenComposer.reset();
    member = newAccount(true);
  }

  @AfterEach
  void closeEveryStreamThenRemoveTheAccounts() throws Exception {
    clients.closeStreams();
    // Closed clients are seen by the pings; a stream gives its permit back once it has ended.
    assertThat(waitFor(() -> clients.permitsGivenBack(permits, LIMIT)))
        .as("streams and permits of the test given back")
        .isTrue();
    clients.deleteAccounts();
  }

  @Nested
  @DisplayName("Streams held by one account")
  class StreamsHeldByOneAccount {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.stream.StreamPrincipalLimitApiTest#routes")
    @DisplayName("given a token client holding the limit, should answer 429 to the next stream")
    void given_tokenClientHoldingTheLimit_should_answer429ToTheNextStream(String uri)
        throws Exception {
      // Arrange
      openMany(uri, member, LIMIT);

      // Act
      Open beyond = openKept(uri, member);

      // Assert
      // The request is the one an EventSource sends: Accept is text/event-stream only.
      assertThat(beyond.status()).as("the stream beyond the limit").startsWith("HTTP/1.1 429");
      assertThat(beyond.headers())
          .as("headers of the refusal")
          .anyMatch(h -> h.toLowerCase(Locale.ROOT).startsWith("retry-after: 30"))
          .noneMatch(h -> h.toLowerCase(Locale.ROOT).startsWith("content-type:"));
      assertThat(opened.subList(0, LIMIT))
          .extracting(Open::status)
          .as("the streams within the limit")
          .allMatch(status -> status.startsWith("HTTP/1.1 200"));
    }

    @Test
    @DisplayName("given token requests with no cookie, should create no session")
    void given_tokenRequestsWithNoCookie_should_createNoSession() throws Exception {
      // Act
      openMany(STREAM_URI, member, 3);

      // Assert
      assertThat(opened)
          .extracting(Open::status)
          .allMatch(status -> status.startsWith("HTTP/1.1 200"));
      assertThat(sessionsOf(member)).as("sessions of the account in the store").isEmpty();
      assertThat(opened)
          .flatExtracting(Open::headers)
          .as("headers of the streams")
          .noneMatch(h -> h.toLowerCase(Locale.ROOT).startsWith("set-cookie:"));
      // The same lookup finds a session indexed for the account, as a login indexes it.
      Session indexed = sessionStore().createSession();
      indexed.setAttribute(PRINCIPAL_NAME_INDEX_NAME, member.id());
      sessionStore().save(indexed);
      try {
        assertThat(sessionsOf(member))
            .as("the session indexed for the account")
            .containsOnlyKeys(indexed.getId());
      } finally {
        sessionStore().deleteById(indexed.getId());
      }
    }

    @Test
    @DisplayName("given a stream closed at the limit, should accept a new one and deliver pings")
    void given_streamClosedAtTheLimit_should_acceptANewOneAndDeliverPings() throws Exception {
      // Arrange
      openMany(STREAM_URI, member, LIMIT);
      for (Open stream : opened) {
        assertThat(readUntilPing(stream)).as("a ping on a stream within the limit").isTrue();
      }
      opened.removeFirst().socket().close();
      assertThat(waitFor(() -> canTake(permits, member, 1))).as("closed stream seen").isTrue();

      // Act
      Open replacement = openKept(STREAM_URI, member);

      // Assert
      assertThat(replacement.status()).as("the stream after one closed").startsWith("HTTP/1.1 200");
      assertThat(readUntilPing(replacement)).as("a ping on the new stream").isTrue();
    }

    @Test
    @DisplayName("given an account holding the limit, should not affect another account")
    void given_accountHoldingTheLimit_should_notAffectAnotherAccount() throws Exception {
      // Arrange
      Account other = newAccount(true);
      openMany(STREAM_URI, member, LIMIT);

      // Act
      Open ofOther = openKept(STREAM_URI, other);

      // Assert
      assertThat(ofOther.status()).as("the stream of the other account").startsWith("HTTP/1.1 200");
    }

    @Test
    @DisplayName(
        "given an account of no tenant holding the limit, should answer 429 to the next ping")
    void given_accountOfNoTenantHoldingTheLimit_should_answer429ToTheNextPingStream()
        throws Exception {
      // Arrange
      Account noTenant = newAccount(false);
      openMany(STREAM_URI, noTenant, LIMIT);

      // Act
      Open beyond = openKept(STREAM_URI, noTenant);

      // Assert
      assertThat(beyond.status()).as("the ping stream beyond the limit").startsWith("HTTP/1.1 429");
      assertThat(opened.subList(0, LIMIT))
          .extracting(Open::status)
          .as("the ping streams within the limit")
          .allMatch(status -> status.startsWith("HTTP/1.1 200"));
    }

    @Test
    @DisplayName("given streams on both routes holding the limit, should answer 429 to the next")
    void given_streamsOnBothRoutesHoldingTheLimit_should_answer429ToTheNext() throws Exception {
      // Arrange
      openMany(STREAM_URI, member, LIMIT - 1);
      openKept(DEFAULT_TENANT_URI, member);

      // Act
      Open beyond = openKept(DEFAULT_TENANT_URI, member);

      // Assert
      assertThat(beyond.status())
          .as("the stream beyond the shared limit")
          .startsWith("HTTP/1.1 429");
    }
  }

  @Nested
  @DisplayName("Permits of an account")
  class PermitsOfAnAccount {

    @Test
    @DisplayName("given a failure between the permit and the stream, should give the permit back")
    void given_aFailureBetweenThePermitAndTheStream_should_giveThePermitBack() {
      // Arrange
      StreamPermits fresh = new StreamPermits(ONE_PERMIT);
      PermissionService failing = mock(PermissionService.class);
      when(failing.isMemberOfTenant(any(), any()))
          .thenThrow(new IllegalStateException("stream not built"));
      StreamService service =
          new StreamService(
              failing, null, null, null, null, null, fresh, StreamService.DEFAULT_BUFFER_SIZE);

      // Act
      assertThatThrownBy(() -> service.makeStreamOfRoute("failing-user", "failing-session", null))
          .isInstanceOf(IllegalStateException.class);

      // Assert
      assertThatCode(() -> fresh.acquire("failing-user"))
          .as("permits held after the failure")
          .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("given a limit below 1, should refuse to start")
    void given_aLimitBelow1_should_refuseToStart() {
      // Act + Assert
      assertThatThrownBy(() -> new StreamPermits(0))
          .as("start with a limit of 0")
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("openaev.stream.max-per-principal");
    }

    @Test
    @DisplayName("given openings racing at the limit, should grant exactly the limit")
    void given_openingsRacingAtTheLimit_should_grantExactlyTheLimit() throws Exception {
      // Arrange
      StreamPermits racing = new StreamPermits(StreamPermits.DEFAULT_MAX_PER_PRINCIPAL);
      AtomicInteger granted = new AtomicInteger();
      CountDownLatch start = new CountDownLatch(1);
      ExecutorService pool = Executors.newFixedThreadPool(2 * LIMIT);
      List<Future<?>> attempts = new ArrayList<>();
      for (int i = 0; i < 2 * LIMIT; i++) {
        attempts.add(
            pool.submit(
                () -> {
                  start.await();
                  try {
                    racing.acquire("racing-user");
                    granted.incrementAndGet();
                  } catch (TooManyStreamsException refused) {
                    // refused beyond the limit
                  }
                  return null;
                }));
      }

      // Act
      start.countDown();
      try {
        for (Future<?> attempt : attempts) {
          attempt.get();
        }
      } finally {
        pool.shutdownNow();
      }

      // Assert
      assertThat(granted.get()).as("permits granted").isEqualTo(LIMIT);
      assertThatThrownBy(() -> racing.acquire("racing-user"))
          .as("permits held")
          .isInstanceOf(TooManyStreamsException.class);
    }
  }

  private Account newAccount(boolean memberOfTheDefaultTenant) {
    Account account = clients.newAccount();
    if (memberOfTheDefaultTenant) {
      tenantHelper.attachUserToTenant(account.id(), Tenant.DEFAULT_TENANT_UUID);
    }
    return account;
  }

  @SuppressWarnings("unchecked")
  private FindByIndexNameSessionRepository<Session> sessionStore() {
    return (FindByIndexNameSessionRepository<Session>) sessionRepository;
  }

  private Map<String, ? extends Session> sessionsOf(Account account) {
    return sessionRepository.findByPrincipalName(account.id());
  }

  private void openMany(String uri, Account account, int count) throws IOException {
    for (int i = 0; i < count; i++) {
      openKept(uri, account);
    }
  }

  private Open openKept(String uri, Account account) throws IOException {
    return clients.open(uri, account);
  }
}

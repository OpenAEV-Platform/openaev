package io.openaev.rest.stream;

import static io.openaev.rest.stream.StreamApi.STREAM_URI;
import static io.openaev.rest.stream.StreamApi.TENANT_STREAM_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.config.DefaultOpenAEVPrincipal;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.rest.exception.TooManyStreamsException;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The streams one account holds on the stream route, opened by an API token client that holds no
 * cookie. Not transactional: the server threads read committed rows.
 */
@DisplayName("Streams held by one account")
class StreamPrincipalLimitApiTest extends IntegrationTest {

  private static final int LIMIT = StreamPermits.DEFAULT_MAX_PER_PRINCIPAL;
  private static final int LOWERED_LIMIT = 2;
  private static final int STATUS_TIMEOUT_MILLIS = 30_000;
  private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(20);
  private static final String DEFAULT_TENANT_URI =
      TENANT_STREAM_URI.replace("{tenantId}", Tenant.DEFAULT_TENANT_UUID);

  static List<String> routes() {
    return List.of(STREAM_URI, DEFAULT_TENANT_URI);
  }

  private record Open(Socket socket, BufferedReader in, String status, List<String> headers) {}

  private record Account(String id, String token) {}

  @Autowired private StreamService streamService;
  @Autowired private UserService userService;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantMembershipCacheManager membershipCache;
  @Autowired private StreamPermits permits;

  @LocalServerPort private int port;

  private final List<Open> opened = new ArrayList<>();
  private final List<Account> accounts = new ArrayList<>();
  private int consumersBefore;
  private int limitBefore;
  private Account member;
  private String memberToken;

  @BeforeEach
  void aMemberOfTheDefaultTenantAndNoStreamYet() {
    consumersBefore = consumers().size();
    limitBefore = (int) ReflectionTestUtils.getField(permits, "maxPerPrincipal");
    member = newAccount(true);
    memberToken = member.token();
  }

  @AfterEach
  void closeEveryStreamThenRemoveTheOtherUser() throws Exception {
    for (Open stream : opened) {
      stream.socket().close();
    }
    opened.clear();
    ReflectionTestUtils.setField(permits, "maxPerPrincipal", limitBefore);
    // The next test starts from the streams this one found: closed clients are seen by the pings.
    assertThat(
            waitFor(
                () ->
                    consumers().size() <= consumersBefore
                        && accounts.stream().allMatch(a -> permits.heldBy(a.id()) == 0)))
        .as("streams and permits of the test given back")
        .isTrue();
    for (Account account : accounts) {
      jdbc.update("DELETE FROM tokens WHERE token_user = ?", account.id());
      jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", account.id());
      jdbc.update("DELETE FROM users WHERE user_id = ?", account.id());
    }
    accounts.clear();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("routes")
  @DisplayName("given a token client holding the limit, should answer 429 to the next stream")
  void given_tokenClientHoldingTheLimit_should_answer429ToTheNextStream(String uri)
      throws Exception {
    // Arrange
    for (int i = 0; i < LIMIT; i++) {
      opened.add(open(uri, memberToken));
    }

    // Act
    Open beyond = open(uri, memberToken);
    opened.add(beyond);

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
  @DisplayName("given token requests with no cookie, should create no session row")
  void given_tokenRequestsWithNoCookie_should_createNoSessionRow() throws Exception {
    // Arrange
    int sessionsBefore = sessionRows();

    // Act
    for (int i = 0; i < 3; i++) {
      opened.add(open(STREAM_URI, memberToken));
    }

    // Assert
    assertThat(opened)
        .extracting(Open::status)
        .allMatch(status -> status.startsWith("HTTP/1.1 200"));
    assertThat(sessionRows() - sessionsBefore).as("session rows created").isZero();
  }

  @Test
  @DisplayName("given a stream closed at the limit, should accept a new one and deliver pings")
  void given_streamClosedAtTheLimit_should_acceptANewOneAndDeliverPings() throws Exception {
    // Arrange
    for (int i = 0; i < LIMIT; i++) {
      opened.add(open(STREAM_URI, memberToken));
    }
    for (Open stream : opened) {
      assertThat(readUntilPing(stream)).as("a ping on a stream within the limit").isTrue();
    }
    opened.removeFirst().socket().close();
    int held = consumers().size();
    assertThat(waitFor(() -> consumers().size() < held)).as("closed stream seen").isTrue();

    // Act
    Open replacement = open(STREAM_URI, memberToken);
    opened.add(replacement);

    // Assert
    assertThat(replacement.status()).as("the stream after one closed").startsWith("HTTP/1.1 200");
    assertThat(readUntilPing(replacement)).as("a ping on the new stream").isTrue();
  }

  @Test
  @DisplayName("given an account holding the limit, should not affect another account")
  void given_accountHoldingTheLimit_should_notAffectAnotherAccount() throws Exception {
    // Arrange
    Account other = newAccount(true);
    for (int i = 0; i < LIMIT; i++) {
      opened.add(open(STREAM_URI, memberToken));
    }

    // Act
    Open ofOther = open(STREAM_URI, other.token());
    opened.add(ofOther);

    // Assert
    assertThat(ofOther.status()).as("the stream of the other account").startsWith("HTTP/1.1 200");
  }

  @Test
  @DisplayName(
      "given an account of no tenant holding the limit, should answer 429 to the next ping")
  void given_accountOfNoTenantHoldingTheLimit_should_answer429ToTheNextPingStream()
      throws Exception {
    // Arrange
    ReflectionTestUtils.setField(permits, "maxPerPrincipal", LOWERED_LIMIT);
    Account noTenant = newAccount(false);
    for (int i = 0; i < LOWERED_LIMIT; i++) {
      opened.add(open(STREAM_URI, noTenant.token()));
    }

    // Act
    Open beyond = open(STREAM_URI, noTenant.token());
    opened.add(beyond);

    // Assert
    assertThat(beyond.status()).as("the ping stream beyond the limit").startsWith("HTTP/1.1 429");
    assertThat(opened.subList(0, LOWERED_LIMIT))
        .extracting(Open::status)
        .as("the ping streams within the limit")
        .allMatch(status -> status.startsWith("HTTP/1.1 200"));
  }

  @Test
  @DisplayName("given streams on both routes holding the limit, should answer 429 to the next")
  void given_streamsOnBothRoutesHoldingTheLimit_should_answer429ToTheNext() throws Exception {
    // Arrange
    ReflectionTestUtils.setField(permits, "maxPerPrincipal", LOWERED_LIMIT);
    opened.add(open(STREAM_URI, memberToken));
    opened.add(open(DEFAULT_TENANT_URI, memberToken));

    // Act
    Open beyond = open(DEFAULT_TENANT_URI, memberToken);
    opened.add(beyond);

    // Assert
    assertThat(beyond.status()).as("the stream beyond the shared limit").startsWith("HTTP/1.1 429");
  }

  @Test
  @DisplayName("given a failure between the permit and the stream, should give the permit back")
  void given_aFailureBetweenThePermitAndTheStream_should_giveThePermitBack() {
    // Arrange
    StreamPermits fresh = new StreamPermits(StreamPermits.DEFAULT_MAX_PER_PRINCIPAL);
    TenantMembershipCacheManager failing = mock(TenantMembershipCacheManager.class);
    when(failing.findTenantIdsByUserId(any())).thenThrow(new IllegalStateException("cache down"));
    StreamApi api = new StreamApi(mock(StreamService.class), failing, fresh);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new DefaultOpenAEVPrincipal("failing-user", List.of(), false, "en"),
                null,
                List.of()));

    // Act
    try {
      assertThatThrownBy(() -> api.streamFlux(null, new MockHttpServletRequest()))
          .isInstanceOf(IllegalStateException.class);
    } finally {
      SecurityContextHolder.clearContext();
    }

    // Assert
    assertThat(fresh.heldBy("failing-user")).as("permits held after the failure").isZero();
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
    StreamPermits permits = new StreamPermits(StreamPermits.DEFAULT_MAX_PER_PRINCIPAL);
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
                  permits.acquire("racing-user");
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
    assertThat(permits.heldBy("racing-user")).as("permits held").isEqualTo(LIMIT);
  }

  private Account newAccount(boolean memberOfTheDefaultTenant) {
    String token = UUID.randomUUID().toString();
    User user =
        userService.createInternalUser(
            "stream-" + UUID.randomUUID() + "@example.com", "Stream", "Member", token);
    Account account = new Account(user.getId(), token);
    accounts.add(account);
    if (memberOfTheDefaultTenant) {
      jdbc.update(
          "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?)",
          account.id(),
          Tenant.DEFAULT_TENANT_UUID);
      membershipCache.evict(account.id(), Tenant.DEFAULT_TENANT_UUID);
    }
    return account;
  }

  private int sessionRows() {
    return jdbc.queryForObject("SELECT count(*) FROM spring_session", Integer.class);
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> consumers() {
    return (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
  }

  private Open open(String uri, String token) throws IOException {
    Socket socket = new Socket("localhost", port);
    socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
    socket
        .getOutputStream()
        .write(
            ("GET "
                    + uri
                    + " HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n"
                    + "Authorization: Bearer "
                    + token
                    + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
    socket.getOutputStream().flush();
    BufferedReader in =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    String status = in.readLine();
    List<String> headers = new ArrayList<>();
    if (status.startsWith("HTTP/1.1 429")) {
      String line;
      while ((line = in.readLine()) != null && !line.isEmpty()) {
        headers.add(line);
      }
    }
    return new Open(socket, in, status, headers);
  }

  private static boolean readUntilPing(Open stream) throws IOException {
    String line;
    while ((line = stream.in().readLine()) != null) {
      if (line.startsWith("event:ping")) {
        return true;
      }
    }
    return false;
  }

  private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
    Instant deadline = Instant.now().plus(CLEANUP_TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) {
        return true;
      }
      Thread.sleep(200);
    }
    return condition.getAsBoolean();
  }
}

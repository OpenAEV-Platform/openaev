package io.openaev.rest.stream;

import io.openaev.database.model.User;
import io.openaev.service.StreamPermits;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import io.openaev.service.exception.TooManyStreamsException;
import io.openaev.utils.fixtures.TokenFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.TokenComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Streams opened on a real port by API token clients, with the token alone and no cookie, and the
 * accounts that hold them. The accounts are committed, so a test deletes them when it ends.
 */
final class StreamTokenClients {

  static final String PING_LINE = "event:" + StreamService.EVENT_TYPE_PING;
  private static final int STATUS_TIMEOUT_MILLIS = 30_000;
  private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(20);

  /** A stream opened by a token client: its status line, its headers, and its body. */
  record Open(Socket socket, BufferedReader in, String status, List<String> headers) {}

  record Account(User user, String token) {
    String id() {
      return user.getId();
    }
  }

  private final int port;
  private final UserService userService;
  private final UserComposer userComposer;
  private final TokenComposer tokenComposer;
  private final List<Open> opened = new ArrayList<>();
  private final List<Account> accounts = new ArrayList<>();

  StreamTokenClients(
      int port, UserService userService, UserComposer userComposer, TokenComposer tokenComposer) {
    this.port = port;
    this.userService = userService;
    this.userComposer = userComposer;
    this.tokenComposer = tokenComposer;
  }

  /** An account with an API token, member of no tenant. */
  Account newAccount() {
    String token = UUID.randomUUID().toString();
    User user =
        userComposer
            .forUser(UserFixture.getUserWithDefaultEmail())
            .withToken(tokenComposer.forToken(TokenFixture.getTokenWithValue(token)))
            .persist()
            .get();
    accounts.add(new Account(user, token));
    return accounts.getLast();
  }

  /** Opens a stream as an EventSource does, with the token alone, and reads its headers. */
  Open open(String uri, Account account) throws IOException {
    Socket socket = new Socket("localhost", port);
    socket.setSoTimeout(STATUS_TIMEOUT_MILLIS);
    socket
        .getOutputStream()
        .write(
            ("GET "
                    + uri
                    + " HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n"
                    + "Authorization: Bearer "
                    + account.token()
                    + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
    socket.getOutputStream().flush();
    BufferedReader in =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    String status = in.readLine();
    List<String> headers = new ArrayList<>();
    String line;
    while ((line = in.readLine()) != null && !line.isEmpty()) {
      headers.add(line);
    }
    opened.add(new Open(socket, in, status, headers));
    return opened.getLast();
  }

  /** The streams opened since the last {@link #closeStreams}, in order. */
  List<Open> opened() {
    return opened;
  }

  List<Account> accounts() {
    return accounts;
  }

  /** The server sees a closed client on the next ping it writes, not at once. */
  void closeStreams() throws IOException {
    for (Open stream : opened) {
      stream.socket().close();
    }
    opened.clear();
  }

  /**
   * Whether every account can take the whole limit of permits again, so its streams have given
   * theirs back. The permits taken to check are given back at once.
   */
  boolean permitsGivenBack(StreamPermits permits, int limit) {
    return accounts.stream().allMatch(account -> canTake(permits, account, limit));
  }

  static boolean canTake(StreamPermits permits, Account account, int count) {
    List<StreamPermits.Permit> taken = new ArrayList<>();
    try {
      for (int i = 0; i < count; i++) {
        taken.add(permits.acquire(account.id()));
      }
      return true;
    } catch (TooManyStreamsException refused) {
      return false;
    } finally {
      taken.forEach(StreamPermits.Permit::release);
    }
  }

  /**
   * Deleting a user deletes its tokens and memberships with it, and evicts the cached memberships
   * the stream route reads.
   */
  void deleteAccounts() {
    accounts.forEach(account -> userService.delete(account.id()));
    accounts.clear();
  }

  static boolean readUntilPing(Open stream) throws IOException {
    String line;
    while ((line = stream.in().readLine()) != null) {
      if (line.startsWith(PING_LINE)) {
        return true;
      }
    }
    return false;
  }

  static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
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

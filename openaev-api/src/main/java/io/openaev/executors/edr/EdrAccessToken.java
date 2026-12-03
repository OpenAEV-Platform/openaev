package io.openaev.executors.edr;

import java.io.IOException;
import java.time.Instant;
import lombok.RequiredArgsConstructor;

/** The token to call an EDR API. A new one is asked 5 minutes before it expires. */
@RequiredArgsConstructor
public class EdrAccessToken {

  private static final long REFRESH_BEFORE_EXPIRY_SECONDS = 300;

  /** A token the EDR gave and how many seconds it stays valid. */
  public record NewToken(String value, long validSeconds) {}

  @FunctionalInterface
  public interface Login {
    NewToken login() throws IOException;
  }

  private final Login login;
  private String token;
  private Instant expiresAt = Instant.EPOCH;

  public synchronized String value() throws IOException {
    if (Instant.now().isAfter(expiresAt.minusSeconds(REFRESH_BEFORE_EXPIRY_SECONDS))) {
      NewToken newToken = login.login();
      token = newToken.value();
      expiresAt = Instant.now().plusSeconds(newToken.validSeconds());
    }
    return token;
  }
}

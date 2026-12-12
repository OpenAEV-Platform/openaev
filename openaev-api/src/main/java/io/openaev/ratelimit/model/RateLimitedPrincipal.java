package io.openaev.ratelimit.model;

import static io.openaev.helper.CryptoHelper.hashWithSHA256;

import java.util.Objects;
import lombok.Getter;

public class RateLimitedPrincipal {
  /** Length of a SHA-256 hex digest: an identifier held as sent is always shorter than a digest. */
  private static final int DIGEST_LENGTH = 64;

  @Getter private final String identifier;

  /**
   * An identifier of a digest's length or longer is held as its SHA-256 digest, so the size of what
   * the store holds per caller does not depend on what the caller sends.
   */
  public RateLimitedPrincipal(String identifier) {
    this.identifier =
        identifier != null && identifier.length() >= DIGEST_LENGTH
            ? hashWithSHA256(identifier)
            : identifier;
  }

  @Override
  public boolean equals(Object o) {
    if (o instanceof RateLimitedPrincipal) {
      return Objects.equals(identifier, (((RateLimitedPrincipal) o).getIdentifier()));
    }
    return false;
  }

  @Override
  public int hashCode() {
    return Objects.hash(identifier);
  }
}

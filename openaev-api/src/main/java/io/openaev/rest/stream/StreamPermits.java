package io.openaev.rest.stream;

import io.openaev.rest.exception.TooManyStreamsException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * The live streams of each account on this node, across tenants. A permit is taken before the
 * response is committed and given back once, whichever way the stream ends. The permits are kept in
 * memory, so each API node of a deployment applies the limit on its own.
 */
@Component
public class StreamPermits {

  public static final int DEFAULT_MAX_PER_PRINCIPAL = 50;

  private int maxPerPrincipal;

  private final ConcurrentHashMap<String, Integer> held = new ConcurrentHashMap<>();

  /** Refuses to start with a limit below 1, which would refuse every stream. */
  public StreamPermits(
      @Value("${openaev.stream.max-per-principal:" + DEFAULT_MAX_PER_PRINCIPAL + "}")
          int maxPerPrincipal) {
    if (maxPerPrincipal < 1) {
      throw new IllegalStateException(
          "openaev.stream.max-per-principal must be at least 1, got " + maxPerPrincipal);
    }
    this.maxPerPrincipal = maxPerPrincipal;
  }

  /** One permit; releasing it again does nothing. */
  public final class Permit {
    private final String principalId;
    private final AtomicBoolean released = new AtomicBoolean();

    private Permit(String principalId) {
      this.principalId = principalId;
    }

    public void release() {
      if (released.compareAndSet(false, true)) {
        held.computeIfPresent(principalId, (id, count) -> count > 1 ? count - 1 : null);
      }
    }

    /** Gives the permit back when the flux ends, is cancelled or fails. */
    public <T> Flux<T> releasedWhenDone(Flux<T> flux) {
      return flux.doFinally(signal -> release());
    }
  }

  /**
   * Takes a permit, atomically: two openings racing at the limit cannot both pass.
   *
   * @throws TooManyStreamsException when the account holds the limit already
   */
  public Permit acquire(String principalId) {
    boolean[] granted = {false};
    held.compute(
        principalId,
        (id, count) -> {
          int current = count == null ? 0 : count;
          if (current >= maxPerPrincipal) {
            return count;
          }
          granted[0] = true;
          return current + 1;
        });
    if (!granted[0]) {
      throw new TooManyStreamsException();
    }
    return new Permit(principalId);
  }

  int heldBy(String principalId) {
    return held.getOrDefault(principalId, 0);
  }
}

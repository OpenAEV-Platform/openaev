package io.openaev.ratelimit.store.impl;

import static io.openaev.helper.CryptoHelper.hashWithSHA256;
import static io.openaev.ratelimit.config.Limits.MAX_BUCKETS;
import static io.openaev.ratelimit.config.Limits.REFILL_PERIOD_1000MS;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.bucket4j.Bucket;
import io.openaev.ratelimit.model.RateLimitedPrincipal;
import io.openaev.ratelimit.store.Limit;
import io.openaev.ratelimit.store.request.LimitConsumptionRequest;
import io.openaev.ratelimit.store.request.LimitSpecification;
import io.openaev.ratelimit.support.ManualTimeMeter;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("In-memory rate limit store")
class InMemoryBucketStoreTest {
  private static final String ADDRESS = "all endpoints";
  private static final LimitSpecification ONE_PER_PERIOD = new LimitSpecification(1L);
  private static final int CALLERS_OVER_CAP = 1_000;

  private final AtomicLong createdBuckets = new AtomicLong();
  private boolean bucketCreationRefused;
  private ManualTimeMeter clock;
  private InMemoryBucketStore store;

  @BeforeEach
  void setUp() {
    clock = new ManualTimeMeter();
    BucketFactory countingFactory =
        new BucketFactory(null, clock) {
          @Override
          public Bucket createLimit(LimitConsumptionRequest key) {
            if (bucketCreationRefused) {
              throw new IllegalStateException("bucket creation refused");
            }
            createdBuckets.incrementAndGet();
            return super.createLimit(key);
          }
        };
    store = new InMemoryBucketStore(countingFactory);
  }

  private Limit consume(String identifier) {
    return store.tryConsume(
        new LimitConsumptionRequest(new RateLimitedPrincipal(identifier), ADDRESS, ONE_PER_PERIOD));
  }

  /** With bucket creation refused, a caller is served only from a bucket the store holds. */
  private boolean holdsBucketFor(String identifier) {
    try {
      consume(identifier);
      return true;
    } catch (IllegalStateException creationRefused) {
      return false;
    }
  }

  @Nested
  @DisplayName("Idle buckets")
  class IdleBuckets {
    @Test
    @DisplayName("A bucket idle for one and a half refill periods refills on its first schedule")
    void given_idleTimeOfOneAndAHalfRefillPeriods_should_refillOnTheScheduleOfTheFirstRequest() {
      // Arrange
      consume("198.51.100.1");
      clock.advanceMillis(REFILL_PERIOD_1000MS + REFILL_PERIOD_1000MS / 2);
      Limit afterIdleTime = consume("198.51.100.1");
      clock.advanceMillis(REFILL_PERIOD_1000MS / 2);

      // Act
      Limit atNextRefill = consume("198.51.100.1");

      // Assert
      assertThat(afterIdleTime.getIsRateLimited()).isFalse();
      assertThat(atNextRefill.getIsRateLimited()).isFalse();
      assertThat(createdBuckets).hasValue(1);
    }

    @Test
    @DisplayName("A bucket idle for less than a refill period answers for its caller")
    void given_bucketIdleForLessThanARefillPeriod_should_refuseTheCallerPastTheLimit() {
      // Arrange
      consume("198.51.100.1");
      clock.advanceMillis(REFILL_PERIOD_1000MS - 1);

      // Act
      Limit limit = consume("198.51.100.1");

      // Assert
      assertThat(limit.getIsRateLimited()).isTrue();
      assertThat(limit.getReset()).isEqualTo(1L);
      assertThat(createdBuckets).hasValue(1);
    }
  }

  @Nested
  @DisplayName("Number of buckets")
  class NumberOfBuckets {
    @Test
    @DisplayName("The store holds at most the maximum number of buckets")
    void given_moreCallersThanTheMaximum_should_holdAtMostTheMaximum() {
      // Arrange
      long callers = MAX_BUCKETS + CALLERS_OVER_CAP;
      for (long i = 0; i < callers; i++) {
        consume("caller-" + i);
      }
      bucketCreationRefused = true;

      // Act
      long heldBuckets =
          LongStream.range(0, callers).filter(i -> holdsBucketFor("caller-" + i)).count();

      // Assert
      assertThat(createdBuckets).hasValue(callers);
      assertThat(heldBuckets).isEqualTo(MAX_BUCKETS);
    }
  }

  @Nested
  @DisplayName("Caller identifiers")
  class CallerIdentifiers {
    static IntStream identifierLengthsFromADigestLength() {
      return IntStream.of(hashWithSHA256("").length(), 8_000);
    }

    @ParameterizedTest(name = "identifier of {0} characters")
    @MethodSource("identifierLengthsFromADigestLength")
    @DisplayName("An identifier of a digest's length or longer is held as its digest")
    void given_identifierOfADigestLengthOrMore_should_holdItsDigest(int length) {
      // Arrange
      String identifier = "x".repeat(length);

      // Act
      RateLimitedPrincipal principal = new RateLimitedPrincipal(identifier);

      // Assert
      assertThat(principal.getIdentifier()).isEqualTo(hashWithSHA256(identifier));
    }

    @Test
    @DisplayName("An identifier shorter than a digest is held as sent")
    void given_identifierShorterThanADigest_should_holdItAsSent() {
      // Arrange
      String identifier = "2001:db8:ffff:ffff:ffff:ffff:ffff:ffff";

      // Act
      RateLimitedPrincipal principal = new RateLimitedPrincipal(identifier);

      // Assert
      assertThat(principal.getIdentifier()).isEqualTo(identifier);
    }

    @Test
    @DisplayName("Two long identifiers that differ get one bucket each")
    void given_twoLongIdentifiersThatDiffer_should_countThemApart() {
      // Arrange
      String prefix = "x".repeat(8_000);
      consume(prefix + "a");

      // Act
      Limit sameCaller = consume(prefix + "a");
      Limit otherCaller = consume(prefix + "b");

      // Assert
      assertThat(sameCaller.getIsRateLimited()).isTrue();
      assertThat(otherCaller.getIsRateLimited()).isFalse();
    }
  }
}

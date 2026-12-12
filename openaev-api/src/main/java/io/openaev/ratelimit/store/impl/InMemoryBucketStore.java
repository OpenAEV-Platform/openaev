package io.openaev.ratelimit.store.impl;

import static io.openaev.ratelimit.config.Limits.MAX_BUCKETS;
import static io.openaev.ratelimit.config.Limits.REFILL_PERIOD_1000MS;
import static io.openaev.ratelimit.config.Limits.TOKEN_PER_HIT;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import io.openaev.ratelimit.store.LimitFactory;
import io.openaev.ratelimit.store.Store;
import io.openaev.ratelimit.store.request.LimitConsumptionRequest;
import java.time.Duration;

public class InMemoryBucketStore implements Store {
  private final Cache<LimitConsumptionRequest, Bucket> buckets;
  private final LimitFactory<Bucket> bucketFactory;

  /**
   * A bucket idle for a whole refill period is full again, so the store drops it and creates a full
   * one on the next request. The expiry reads the clock the buckets refill with; maintenance runs
   * on the calling thread, with no background pool.
   */
  public InMemoryBucketStore(LimitFactory<Bucket> bucketFactory, TimeMeter timeMeter) {
    this.bucketFactory = bucketFactory;
    this.buckets =
        Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMillis(REFILL_PERIOD_1000MS))
            .maximumSize(MAX_BUCKETS)
            .ticker(timeMeter::currentTimeNanos)
            .executor(Runnable::run)
            .build();
  }

  @Override
  public Limit tryConsume(LimitConsumptionRequest key) {
    Bucket bucket = buckets.get(key, bucketFactory::createLimit);
    ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(TOKEN_PER_HIT);
    return new Limit(
        key.getSpecification().rps(),
        probe.getRemainingTokens(),
        Math.ceilDivExact(probe.getNanosToWaitForRefill(), 1_000_000_000L),
        !probe.isConsumed());
  }
}

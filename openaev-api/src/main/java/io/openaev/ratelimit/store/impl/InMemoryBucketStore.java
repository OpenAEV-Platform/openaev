package io.openaev.ratelimit.store.impl;

import static io.openaev.ratelimit.config.Limits.MAX_BUCKETS;
import static io.openaev.ratelimit.config.Limits.TOKEN_PER_HIT;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.openaev.ratelimit.store.LimitFactory;
import io.openaev.ratelimit.store.Store;
import io.openaev.ratelimit.store.request.LimitConsumptionRequest;

public class InMemoryBucketStore implements Store {
  private final Cache<LimitConsumptionRequest, Bucket> buckets;
  private final LimitFactory<Bucket> bucketFactory;

  /**
   * A bucket refills on a schedule set by its first request, so the store drops a bucket only past
   * the maximum number of buckets. Maintenance runs on the calling thread, with no background pool.
   */
  public InMemoryBucketStore(LimitFactory<Bucket> bucketFactory) {
    this.bucketFactory = bucketFactory;
    this.buckets = Caffeine.newBuilder().maximumSize(MAX_BUCKETS).executor(Runnable::run).build();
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

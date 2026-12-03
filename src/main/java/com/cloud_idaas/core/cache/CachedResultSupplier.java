package com.cloud_idaas.core.cache;

import com.cloud_idaas.core.cache.strategy.OneCallerBlocksPrefetchStrategy;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.exception.ConcurrentOperationException;
import com.cloud_idaas.core.internal.RefreshWarning;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * CachedResultSupplier is the core class of the caching mechanism, implementing the Supplier interface.
 * It provides a time-based caching mechanism, including expiration checking, prefetching strategy and other features.
 *
 * @param <T> The type of the cached value
 */
public class CachedResultSupplier<T> implements Supplier<T> {

    // Default maximum blocking refresh wait time
    private static final Duration BLOCKING_REFRESH_MAX_WAIT = Duration.ofSeconds(5);

    private static final Duration JITTER_START = Duration.ofMinutes(5);

    private static final Duration JITTER_RANGE = Duration.ofMinutes(5);

    // Current cached value
    private volatile RefreshResult<T> cachedValue;

    // A value fetched inside its own prefetch window must not immediately trigger another fetch.
    private volatile RefreshResult<T> prefetchHandledValue;

    // Value supplier, used to retrieve new values
    private final Supplier<RefreshResult<T>> valueSupplier;

    // Prefetch strategy
    private final PrefetchStrategy prefetchStrategy;

    // Clock source, pluggable for easier testing
    private final Clock clock;

    // Refresh lock, used to prevent frequent refreshing
    private final ReentrantLock refreshLock = new ReentrantLock();

    // Stale value behavior strategy
    private final StaleValueBehavior staleValueBehavior;

    private static final String REFRESH_TIMEOUT = "RefreshTimeout";
    private static final RefreshWarning WAIT_TIMEOUT_WARNING = RefreshWarning.forClass(CachedResultSupplier.class,
            "Timed out waiting for credential refresh, reusing cached value");
    private static final RefreshWarning FALLBACK_WARNING = RefreshWarning.forClass(CachedResultSupplier.class,
            "Credential refresh failed, reusing cached value");

    /**
     * Private constructor, can only create instance via Builder
     */
    private CachedResultSupplier(Builder<T> builder) {
        this.valueSupplier = builder.valueSupplier;
        this.prefetchStrategy = builder.prefetchStrategy;
        this.clock = builder.clock;
        this.staleValueBehavior = builder.staleValueBehavior;
    }

    /**
     * Get cached value
     *
     * @return The cached value
     * @throws ConcurrentOperationException if the first refresh is still in progress after the wait times out
     * @throws CacheException if an existing value cannot be reused after a refresh failure or timeout
     */
    @Override
    public T get() {
        RefreshResult<T> localCachedValue = cachedValue;

        // Check if cache has expired
        if (cacheIsStale(localCachedValue)) {
            refreshCache(localCachedValue);
            localCachedValue = cachedValue;
        }
        // Confirm
        if (localCachedValue == null) {
            throw new ConcurrentOperationException();
        }

        // Check if prefetching is needed
        if (!cacheIsStale(localCachedValue) && shouldInitiateCachePrefetch(localCachedValue)) {
            RefreshResult<T> observedValue = localCachedValue;
            prefetchStrategy.prefetch(() -> {
                try {
                    refreshCache(observedValue);
                } catch (CacheException e) {
                    // Prefetch is opportunistic. Recheck after IO, including any concurrent replacement.
                    RefreshResult<T> current = cachedValue;
                    if (cacheIsStale(current)) {
                        throw e;
                    }
                    if (e.getClass() == CacheException.class && REFRESH_TIMEOUT.equals(e.getErrorCode())) {
                        WAIT_TIMEOUT_WARNING.report(e);
                    } else {
                        FALLBACK_WARNING.report(e);
                    }
                }
            });
            localCachedValue = cachedValue;
        }

        // A prefetch or concurrent reader may publish a replacement while we check the old deadline.
        while (isExpired(localCachedValue)) {
            RefreshResult<T> current = cachedValue;
            if (current == localCachedValue) {
                throw new CacheException(new IllegalStateException("Credential is expired"));
            }
            localCachedValue = current;
        }

        return localCachedValue.getValue();
    }

    /**
     * Check if cache has expired
     *
     * @param refreshResult The cache result
     * @return True if expired, otherwise false
     */
    private boolean cacheIsStale(RefreshResult<T> refreshResult) {
        if (refreshResult == null) {
            return true;
        }
        return isExpired(refreshResult) || (refreshResult.getStaleTime() != null
                && !clock.instant().isBefore(refreshResult.getStaleTime()));
    }

    private boolean isExpired(RefreshResult<T> result) {
        return result.getExpiresAt() != null && !clock.instant().isBefore(result.getExpiresAt());
    }

    /**
     * Check if cache prefetching should be initiated
     *
     * @param refreshResult The cache result
     * @return True if prefetching should be initiated, otherwise false
     */
    private boolean shouldInitiateCachePrefetch(RefreshResult<T> refreshResult) {
        if (refreshResult == null || refreshResult == prefetchHandledValue) {
            return false;
        }
        Instant prefetchTime = refreshResult.getPrefetchTime();
        return prefetchTime != null && !clock.instant().isBefore(prefetchTime);
    }

    /**
     * Refresh cache
     */
    private void refreshCache(RefreshResult<T> observedValue) {
        boolean lockAcquired;
        try {
            lockAcquired = refreshLock.tryLock(BLOCKING_REFRESH_MAX_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            handleFetchFailure(e);
            return;
        }
        if (!lockAcquired) {
            ConcurrentOperationException timeout =
                    new ConcurrentOperationException(REFRESH_TIMEOUT, "Timed out waiting for credential refresh");
            RefreshResult<T> current = cachedValue;
            // A cold caller has no result to fall back to. Preserve the original concurrency exception type.
            if (current == null) throw timeout;
            if (!mayReuseAfterFailure(current)) {
                throw new CacheException(timeout.getErrorCode(), timeout.getErrorMessage(), timeout);
            }
            WAIT_TIMEOUT_WARNING.report(timeout);
            return;
        }

        try {
            // Coalesce callers that observed the same value, but never skip a stale refresh.
            if (cachedValue != observedValue && !cacheIsStale(cachedValue)) {
                return;
            }
            // Double-check if refresh is still needed
            if (!cacheIsStale(cachedValue) && !shouldInitiateCachePrefetch(cachedValue)) {
                return;
            }

            // Execute the actual refresh logic
            Instant fetchStartedAt = clock.instant();
            RefreshResult<T> refreshedValue = valueSupplier.get();
            
            // Apply jitter
            handleFetchedSuccess(refreshedValue, fetchStartedAt);
        } catch (Exception e) {
            handleFetchFailure(e);
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * Handle the newly fetched value
     *
     * @param refreshedValue The newly fetched value
     * @param fetchStartedAt Conservative start of relative credential validity
     */
    private void handleFetchedSuccess(RefreshResult<T> refreshedValue, Instant fetchStartedAt) {
        // Apply jitter to staleTime and prefetchTime
        Instant staleTime = refreshedValue.getStaleTime();
        Instant prefetchTime = refreshedValue.getPrefetchTime();
        Instant expiry = refreshedValue.getExpiresAt();
        if (!refreshedValue.hasResolvedTokenLifetime() && refreshedValue.getValue() instanceof IDaaSTokenResponse) {
            IDaaSTokenResponse token = (IDaaSTokenResponse) refreshedValue.getValue();
            if (token.getExpiresAt() > 0) {
                expiry = earlier(expiry, Instant.ofEpochSecond(token.getExpiresAt()));
            }
            if (token.getExpiresIn() > 0) {
                expiry = earlier(expiry, fetchStartedAt.plusSeconds(token.getExpiresIn()));
            }
        }

        if (expiry != null) {
            Instant now = clock.instant();
            if (!now.isBefore(expiry)) {
                throw new IllegalStateException("Fetched credential is expired");
            }
            if (staleTime == null && prefetchTime == null) {
                Duration remaining = Duration.between(now, expiry);
                staleTime = RefreshResult.defaultStaleTime(now, remaining);
                prefetchTime = RefreshResult.defaultPrefetchTime(now, remaining);
            }
        }

        if (staleTime == null) {
            staleTime = expiry;
        } else if (!refreshedValue.preservesRefreshTimes()) {
            staleTime = jitterTime(staleTime, expiry);
        }
        if (prefetchTime != null && !refreshedValue.preservesRefreshTimes()) {
            prefetchTime = jitterTime(prefetchTime, staleTime);
        }

        // Update cached value
        RefreshResult<T> fetched = new RefreshResult<>(refreshedValue.getValue(), staleTime, prefetchTime, expiry);
        prefetchHandledValue = prefetchTime != null && !clock.instant().isBefore(prefetchTime) ? fetched : null;
        cachedValue = fetched;
    }

    private static Instant earlier(Instant first, Instant second) {
        return first == null || second.isBefore(first) ? second : first;
    }

    /**
     * Handle failure when fetching value
     *
     * @param exception Exception
     */
    private void handleFetchFailure(Exception exception) {
        // The calling thread owns cancellation even when its refresh policy allows fallback.
        if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
        if (!mayReuseAfterFailure(cachedValue)) throw new CacheException(exception);
        FALLBACK_WARNING.report(exception);
    }

    private boolean mayReuseAfterFailure(RefreshResult<T> current) {
        return staleValueBehavior != StaleValueBehavior.STRICT && current != null && !isExpired(current)
                && (staleValueBehavior != StaleValueBehavior.LENIENT || current.getExpiresAt() != null);
    }

    /**
     * Apply jitter to specified time
     *
     * @param time       Original time
     * @return Time with added jitter
     */
    private Instant jitterTime(Instant time, Instant nextPhase) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Duration delay = JITTER_START.plusMillis(random.nextLong(JITTER_RANGE.toMillis()));
        if (nextPhase != null) {
            if (!time.isBefore(nextPhase)) {
                return nextPhase;
            }
            // Always reserve at least half of the following phase, even for subsecond lifetimes.
            Duration maximum = Duration.between(time, nextPhase).dividedBy(2);
            if (delay.compareTo(maximum) > 0) {
                long nanos = maximum.toNanos(); // maximum is smaller than the ten-minute delay
                delay = Duration.ofNanos(random.nextLong(nanos + 1));
            }
        }
        return time.plus(delay);
    }

    /**
     * Builder pattern to construct CachedResultSupplier instances
     *
     * @param <T> The type of the cached value
     */
    public static class Builder<T> {
        private final Supplier<RefreshResult<T>> valueSupplier;
        private PrefetchStrategy prefetchStrategy = new OneCallerBlocksPrefetchStrategy();
        private Clock clock = Clock.systemUTC();
        // Credential providers supply their own policy; generic legacy values may have no expiry.
        private StaleValueBehavior staleValueBehavior = StaleValueBehavior.ALLOW;

        /**
         * Constructor for Builder instance
         *
         * @param valueSupplier Value supplier
         */
        public Builder(Supplier<RefreshResult<T>> valueSupplier) {
            this.valueSupplier = valueSupplier;
        }

        /**
         * Set stale value behavior strategy
         *
         * @param staleValueBehavior Stale value behavior strategy
         * @return Builder instance
         */
        public Builder<T> staleValueBehavior(StaleValueBehavior staleValueBehavior) {
            this.staleValueBehavior = Objects.requireNonNull(staleValueBehavior, "staleValueBehavior");
            return this;
        }

        /**
         * Set prefetch strategy
         *
         * @param prefetchStrategy Prefetch strategy
         * @return Builder instance
         */
        public Builder<T> prefetchStrategy(PrefetchStrategy prefetchStrategy) {
            this.prefetchStrategy = prefetchStrategy;
            return this;
        }

        /**
         * Set clock source
         *
         * @param clock Clock source
         * @return Builder instance
         */
        public Builder<T> clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * Build CachedResultSupplier instance
         *
         * @return CachedResultSupplier instance
         */
        public CachedResultSupplier<T> build() {
            return new CachedResultSupplier<>(this);
        }
    }
}

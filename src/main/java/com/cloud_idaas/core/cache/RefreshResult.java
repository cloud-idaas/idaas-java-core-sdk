package com.cloud_idaas.core.cache;

import com.cloud_idaas.core.credential.IDaaSCredential;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.StringJoiner;

/**
 * Result class encapsulating the cache value and related expiration time and prefetch time information
 *
 * @param <T> Type of the cached value
 */
public final class RefreshResult<T> {

    private final T value;
    private final Instant staleTime;
    private final Instant prefetchTime;
    private final Instant expiresAt;
    private final boolean resolvedTokenLifetime;
    private final boolean preserveRefreshTimes;

    /**
     * Constructs a new RefreshResult instance
     *
     * @param value        The actual cached value
     * @param staleTime    Expiration time, after which all threads will block waiting for update
     * @param prefetchTime Prefetch time, after which prefetch operation will be triggered
     */
    public RefreshResult(T value, Instant staleTime, Instant prefetchTime) {
        this(value, staleTime, prefetchTime, null);
    }

    RefreshResult(T value, Instant staleTime, Instant prefetchTime, Instant expiresAt) {
        this(value, staleTime, prefetchTime, expiresAt, false);
    }

    private RefreshResult(T value, Instant staleTime, Instant prefetchTime, Instant expiresAt, boolean resolvedTokenLifetime) {
        this(value, staleTime, prefetchTime, expiresAt, resolvedTokenLifetime, false);
    }

    private RefreshResult(T value, Instant staleTime, Instant prefetchTime, Instant expiresAt,
                          boolean resolvedTokenLifetime, boolean preserveRefreshTimes) {
        this.value = value;
        this.staleTime = staleTime;
        this.prefetchTime = prefetchTime;
        this.expiresAt = expiresAt;
        this.resolvedTokenLifetime = resolvedTokenLifetime;
        this.preserveRefreshTimes = preserveRefreshTimes;
    }

    /** Schedules a token whose absolute deadline was validated at its token endpoint request. */
    public static <C extends IDaaSCredential> RefreshResult<C> forValidatedAccessToken(C token) {
        return forValidatedAccessToken(token, Instant.now());
    }

    /**
     * Schedules a validated access token at the supplied time.
     * @throws IllegalArgumentException if the token has no representable positive deadline after now
     */
    public static <C extends IDaaSCredential> RefreshResult<C> forValidatedAccessToken(C token, Instant now) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(now, "now");
        long expiresAt = token.getExpiresAt();
        if (expiresAt <= 0 || expiresAt > Instant.MAX.getEpochSecond()) {
            throw new IllegalArgumentException("A validated access token must have a valid positive expiresAt");
        }
        Instant expiry = Instant.ofEpochSecond(expiresAt);
        if (!now.isBefore(expiry)) {
            throw new IllegalArgumentException("The access token has already expired");
        }
        Duration remaining = Duration.between(now, expiry);
        return new RefreshResult<>(token, defaultStaleTime(now, remaining),
                defaultPrefetchTime(now, remaining), expiry, true);
    }

    static Instant defaultStaleTime(Instant now, Duration remaining) {
        return now.plus(remaining.multipliedBy(4).dividedBy(5));
    }

    static Instant defaultPrefetchTime(Instant now, Duration remaining) {
        return now.plus(remaining.multipliedBy(2).dividedBy(3));
    }

    boolean hasResolvedTokenLifetime() { return resolvedTokenLifetime; }

    boolean preservesRefreshTimes() { return preserveRefreshTimes; }

    /** Hard expiration bound captured by the cache, independent of refresh jitter. */
    Instant getExpiresAt() { return expiresAt; }

    /**
     * Gets the actual cached value
     *
     * @return Cached value
     */
    public T getValue() {
        return value;
    }

    /**
     * Gets the expiration time
     *
     * @return Expiration time
     */
    public Instant getStaleTime() {
        return staleTime;
    }

    /**
     * Gets the prefetch time
     *
     * @return Prefetch time
     */
    public Instant getPrefetchTime() {
        return prefetchTime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RefreshResult<?> that = (RefreshResult<?>) o;
        return resolvedTokenLifetime == that.resolvedTokenLifetime &&
                preserveRefreshTimes == that.preserveRefreshTimes &&
                Objects.equals(value, that.value) &&
                Objects.equals(staleTime, that.staleTime) &&
                Objects.equals(prefetchTime, that.prefetchTime) &&
                Objects.equals(expiresAt, that.expiresAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value, staleTime, prefetchTime, expiresAt, resolvedTokenLifetime, preserveRefreshTimes);
    }

    @Override
    public String toString() {
        return new StringJoiner(", ", RefreshResult.class.getSimpleName() + "[", "]")
                .add("value=" + value)
                .add("staleTime=" + staleTime)
                .add("prefetchTime=" + prefetchTime)
                .add("expiresAt=" + expiresAt)
                .toString();
    }

    public static <T> RefreshResultBuilder<T> builder(T value) {
        return new RefreshResultBuilder<>(value);
    }

    public static final class RefreshResultBuilder<T> {
        private final T value;
        private Instant staleTime;
        private Instant prefetchTime;
        private Instant expiresAt;
        private boolean preserveRefreshTimes;

        private RefreshResultBuilder(T  value) {
            this.value = value;
        }

        public RefreshResultBuilder<T> staleTime(Instant staleTime) {
            this.staleTime = staleTime;
            return this;
        }

        public RefreshResultBuilder<T> prefetchTime(Instant prefetchTime) {
            this.prefetchTime = prefetchTime;
            return this;
        }

        /** Sets the hard deadline. With no explicit refresh times, the cache derives both from the remaining lifetime. */
        public RefreshResultBuilder<T> expiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
            return this;
        }

        /** Uses the refresh deadlines without adding a random delay. */
        public RefreshResultBuilder<T> preserveRefreshTimes() {
            this.preserveRefreshTimes = true;
            return this;
        }

        public RefreshResult<T> build() {
            return new RefreshResult<>(value, staleTime, prefetchTime, expiresAt, false, preserveRefreshTimes);
        }
    }
}

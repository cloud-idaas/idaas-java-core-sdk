package com.cloud_idaas.core.cache;

import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.exception.ConcurrentOperationException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Regression coverage for hard token expiry without opt-in capability extensions. */
class TokenExpiryRegressionTest {
    private static final Instant START = Instant.parse("2026-11-12T00:00:00Z");

    @Test void staleRefreshFailureOnlyFallsBackBeforeKnownExpiryInLenientMode() {
        for (StaleValueBehavior policy : new StaleValueBehavior[]{StaleValueBehavior.LENIENT, StaleValueBehavior.STRICT}) {
            MutableClock clock = new MutableClock();
            AtomicInteger calls = new AtomicInteger();
            CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
                if (calls.incrementAndGet() > 1) throw new IllegalStateException("refresh failed");
                return RefreshResult.builder("old").staleTime(START.minusSeconds(1000))
                        .expiresAt(START.plusSeconds(1)).build();
            }).staleValueBehavior(policy).clock(clock).build();
            assertEquals("old", cache.get());
            if (policy == StaleValueBehavior.LENIENT) {
                assertEquals("old", cache.get());
            } else {
                assertThrows(CacheException.class, cache::get);
            }
            clock.now = START.plusSeconds(1);
            assertThrows(CacheException.class, cache::get);
            assertEquals(3, calls.get());
        }
    }

    @Test void explicitLenientRequiresAnExpiryBeforeFallingBack() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("refresh failed");
            return RefreshResult.builder("unbounded").staleTime(START.minusSeconds(1000)).build();
        }).staleValueBehavior(StaleValueBehavior.LENIENT).clock(clock).build();
        assertEquals("unbounded", cache.get());
        assertThrows(CacheException.class, cache::get);
    }

    @Test void genericDefaultKeepsLegacyValuesWithoutExpiryOnRefreshFailure() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("refresh failed");
            return new RefreshResult<>("legacy", START.minusSeconds(1000), null);
        }).clock(clock).build();
        assertEquals("legacy", cache.get());
        assertEquals("legacy", cache.get());
        assertEquals(2, calls.get());
    }

    @Test void shortTokenRetainsPrefetchAndBlockingWindowsEvenBelowOneSecond() {
        for (long lifetimeNanos : new long[]{300_000_000_000L, 600_000_000L}) {
            MutableClock clock = new MutableClock();
            AtomicInteger calls = new AtomicInteger();
            AtomicInteger queued = new AtomicInteger();
            CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() ->
                    RefreshResult.builder("response-" + calls.incrementAndGet())
                            .prefetchTime(START.plusNanos(lifetimeNanos * 2 / 3))
                            .staleTime(START.plusNanos(lifetimeNanos * 4 / 5))
                            .expiresAt(START.plusNanos(lifetimeNanos)).build())
                    .prefetchStrategy(updater -> queued.incrementAndGet()).clock(clock).build();
            assertEquals("response-1", cache.get());
            clock.now = START.plusNanos(lifetimeNanos * 79 / 100);
            assertEquals("response-1", cache.get());
            assertEquals(1, queued.get());
            clock.now = START.plusNanos(lifetimeNanos * 91 / 100);
            assertEquals("response-2", cache.get());
            clock.now = START.plusNanos(lifetimeNanos);
            assertThrows(CacheException.class, cache::get);
        }
    }

    @Test void hardExpiryAloneSchedulesPrefetchAndBlockingRefreshFromRemainingLifetime() {
        for (long lifetimeMillis : new long[]{300_000, 600}) {
            MutableClock clock = new MutableClock();
            AtomicInteger calls = new AtomicInteger();
            AtomicInteger prefetches = new AtomicInteger();
            Instant received = START.plusSeconds(30);
            Instant deadline = received.plusMillis(lifetimeMillis);
            CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
                if (calls.incrementAndGet() != 1) throw new IllegalStateException("source unavailable");
                clock.now = received;
                return RefreshResult.builder("old").expiresAt(deadline).build();
            }).clock(clock).prefetchStrategy(update -> prefetches.incrementAndGet())
                    .staleValueBehavior(StaleValueBehavior.LENIENT).build();

            assertEquals("old", cache.get());
            assertEquals(0, prefetches.get());
            clock.now = received.plusMillis(lifetimeMillis * 79 / 100);
            assertEquals("old", cache.get());
            assertEquals(1, prefetches.get());
            assertEquals(1, calls.get());
            clock.now = received.plusMillis(lifetimeMillis * 91 / 100);
            assertEquals("old", cache.get());
            assertEquals(2, calls.get());
            clock.now = deadline;
            assertThrows(CacheException.class, cache::get);
            assertEquals(3, calls.get());
        }
    }

    @Test void explicitBlockingTimeDoesNotEnableAutomaticPrefetch() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() ->
                RefreshResult.builder("value-" + calls.incrementAndGet())
                        .staleTime(START.plusSeconds(59)).expiresAt(START.plusSeconds(60)).build())
                .clock(clock).prefetchStrategy(update -> fail("prefetch was not configured")).build();
        assertEquals("value-1", cache.get());
        clock.now = START.plusSeconds(58);
        assertEquals("value-1", cache.get());
        assertEquals(1, calls.get());
    }

    @Test void humanConsentBeforeTokenIssuanceDoesNotConsumeTheIssuedLifetime() {
        MutableClock clock = new MutableClock();
        Instant issuedAt = Instant.now();
        clock.now = issuedAt.minusSeconds(120);
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            clock.now = issuedAt;
            IDaaSTokenResponse token = new IDaaSTokenResponse();
            token.setAccessToken("after-consent");
            token.setTokenType("Bearer");
            token.setExpiresIn(60);
            return RefreshResult.forValidatedAccessToken(IDaaSTokenResponse.validateAccessToken(token, issuedAt));
        }).clock(clock).build();
        assertEquals("after-consent", cache.get().getAccessToken());
    }

    @Test void expiredSuccessfulPrefetchDoesNotReplaceValidValueAndCanRetry() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            int call = calls.incrementAndGet();
            if (call == 2) return RefreshResult.builder(token("expired", 1)).build();
            return RefreshResult.builder(token(call == 1 ? "valid" : "recovered", 10000))
                    .staleTime(START.plusSeconds(9000)).prefetchTime(START.plusSeconds(500)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("valid", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1500);
        assertEquals("valid", cache.get().getAccessToken());
        assertEquals("recovered", cache.get().getAccessToken());
        assertEquals(3, calls.get());
    }

    @Test void defaultPrefetchActuallyRefreshesBeforeStaleTime() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            return RefreshResult.builder(token(n == 1 ? "first" : "second", 10000))
                    .staleTime(clock.now.plusSeconds(3600)).prefetchTime(clock.now.plusSeconds(600)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1500);
        assertEquals("second", cache.get().getAccessToken());
        assertEquals("second", cache.get().getAccessToken());
        assertEquals(2, calls.get());
    }

    @Test void strictModeRefreshesAtExpiryDespiteLaterStaleTime() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            return result(token(n == 1 ? "first" : "second", n == 1 ? 1 : 60));
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1);
        assertEquals("second", cache.get().getAccessToken());
        assertEquals(2, calls.get());
    }

    @Test void strictModeRejectsAlreadyExpiredRefreshResult() {
        MutableClock clock = new MutableClock();
        IDaaSTokenResponse expired = token("expired", -1);
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> result(expired))
                .clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertThrows(CacheException.class, cache::get);
    }

    @Test void strictModeRechecksExpiryAfterSynchronousPrefetch() {
        MutableClock clock = new MutableClock();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() ->
                RefreshResult.builder(token("first", 3600)).staleTime(START.plusSeconds(3600))
                        .prefetchTime(START.plusSeconds(500)).build())
                .clock(clock).staleValueBehavior(StaleValueBehavior.STRICT)
                .prefetchStrategy(updater -> clock.now = START.plusSeconds(3600)).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1500);
        assertThrows(CacheException.class, cache::get);
    }

    @Test void strictModeDoesNotFallBackToExpiredTokenAfterRefreshFailure() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return result(token("first", 1));
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1);
        assertThrows(CacheException.class, cache::get);
    }

    @Test void synchronousPrefetchReturnsTheNewlyRefreshedValue() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            return RefreshResult.builder(token(n == 1 ? "first" : "second", n == 1 ? 3600 : 7200))
                    .staleTime(START.plusSeconds(7200)).prefetchTime(START.plusSeconds(500)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).prefetchStrategy(updater -> {
            clock.now = START.plusSeconds(3600);
            updater.run();
        }).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1500);
        assertEquals("second", cache.get().getAccessToken());
        assertEquals(2, calls.get());
        assertEquals("second", cache.get().getAccessToken());
        assertEquals(2, calls.get());
    }

    @Test void relativeExpiryStartsBeforeFetchingTheToken() {
        MutableClock clock = new MutableClock();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            IDaaSTokenResponse token = token("slow-response", 0);
            token.setExpiresAt(0);
            token.setExpiresIn(1);
            clock.now = START.plusSeconds(2);
            return result(token);
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertThrows(CacheException.class, cache::get);
    }

    @Test void explicitExpiryProtectsStringCredentialsWhenRefreshFails() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return RefreshResult.builder("identity-token").staleTime(START.plusSeconds(3600))
                    .expiresAt(START.plusSeconds(1)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("identity-token", cache.get());
        clock.now = START.plusSeconds(1);
        assertThrows(CacheException.class, cache::get);
    }

    @Test void legacyAllowModeAlsoHonorsKnownHardExpiry() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        IDaaSTokenResponse first = token("first", 1);
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return result(first);
        }).clock(clock).staleValueBehavior(StaleValueBehavior.ALLOW).build();
        assertSame(first, cache.get());
        clock.now = START.plusSeconds(2);
        assertThrows(CacheException.class, cache::get);
        assertEquals(2, calls.get());
    }

    @Test void expiresInProvidesBoundWhenAbsoluteExpiryIsMissing() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        IDaaSTokenResponse token = token("first", 0);
        token.setExpiresAt(0); token.setExpiresIn(1);
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return result(token);
        })
                .clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertSame(token, cache.get());
        // The bound is captured on fetch, not recomputed on each cached read.
        clock.now = START.plusMillis(999);
        assertSame(token, cache.get());
        clock.now = START.plusSeconds(1);
        assertThrows(CacheException.class, cache::get);
        assertEquals(2, calls.get());
    }

    @Test void strictModeRejectsExpiredTokenWhenRefreshLockTimesOut() throws Exception {
        MutableClock clock = new MutableClock();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> result(token("first", 1)))
                .clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("first", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1);
        java.lang.reflect.Field field = CachedResultSupplier.class.getDeclaredField("refreshLock");
        field.setAccessible(true);
        java.util.concurrent.locks.ReentrantLock lock = (java.util.concurrent.locks.ReentrantLock) field.get(cache);
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        lock.lock();
        try {
            java.util.concurrent.Future<?> call = executor.submit(cache::get);
            java.util.concurrent.ExecutionException failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> call.get(8, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof CacheException);
            CacheException timeout = (CacheException) failure.getCause();
            assertEquals("RefreshTimeout", timeout.getErrorCode());
            assertTrue(timeout.getCause() instanceof ConcurrentOperationException);
        } finally {
            lock.unlock(); executor.shutdownNow();
        }
    }

    @Test void prefetchFailureKeepsValidCacheButFailsAfterExpiry() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return RefreshResult.builder(token("valid", 10000)).staleTime(START.plusSeconds(9000))
                    .prefetchTime(START.plusSeconds(500)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("valid", cache.get().getAccessToken());
        clock.now = START.plusSeconds(1500);
        assertEquals("valid", cache.get().getAccessToken());
        assertEquals(2, calls.get());
        clock.now = START.plusSeconds(10000);
        assertThrows(CacheException.class, cache::get);
    }

    @Test void failedPrefetchRechecksExpiryAfterNetworkDelay() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) {
                clock.now = START.plusSeconds(10000);
                throw new IllegalStateException("synthetic failure");
            }
            return RefreshResult.builder(token("valid", 10000)).staleTime(START.plusSeconds(9000))
                    .prefetchTime(START.plusSeconds(500)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        cache.get();
        clock.now = START.plusSeconds(1500);
        assertThrows(CacheException.class, cache::get);
    }

    @Test void earliestOfExplicitAbsoluteAndRelativeExpiryIsEnforced() {
        for (int earliest = 0; earliest < 3; earliest++) {
            MutableClock clock = new MutableClock();
            AtomicInteger calls = new AtomicInteger();
            IDaaSTokenResponse value = token("bounded", earliest == 1 ? 60 : 3600);
            value.setExpiresIn(earliest == 2 ? 60 : 3600);
            final long explicit = earliest == 0 ? 60 : 7200;
            CachedResultSupplier<IDaaSTokenResponse> cache = new CachedResultSupplier.Builder<>(() -> {
                if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
                return RefreshResult.builder(value).expiresAt(START.plusSeconds(explicit))
                        .staleTime(START.plusSeconds(8000)).build();
            }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
            assertSame(value, cache.get());
            clock.now = START.plusSeconds(59);
            assertSame(value, cache.get());
            clock.now = START.plusSeconds(60);
            assertThrows(CacheException.class, cache::get);
            assertEquals(2, calls.get());
        }
    }

    private static IDaaSTokenResponse token(String value, long seconds) {
        IDaaSTokenResponse token = new IDaaSTokenResponse();
        token.setAccessToken(value); token.setExpiresAt(START.plusSeconds(seconds).getEpochSecond());
        return token;
    }

    private static RefreshResult<IDaaSTokenResponse> result(IDaaSTokenResponse token) {
        return RefreshResult.builder(token).staleTime(START.plusSeconds(300))
                .prefetchTime(START.plusSeconds(200)).build();
    }

    private static final class MutableClock extends Clock {
        private Instant now = START;
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
}

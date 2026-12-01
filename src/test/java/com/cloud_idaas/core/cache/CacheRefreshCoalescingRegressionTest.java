package com.cloud_idaas.core.cache;

import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.exception.ConcurrentOperationException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Captures the cache version when asynchronous work is submitted, not when it runs. */
class CacheRefreshCoalescingRegressionTest {
    private static final Instant NOW = Instant.parse("2026-11-13T00:00:00Z");

    private static RefreshResult<String> result(String value, boolean expired) {
        return RefreshResult.builder(value).expiresAt(NOW.plusSeconds(expired ? -1 : 3600))
                .staleTime(NOW.plusSeconds(3600)).prefetchTime(NOW.plusSeconds(500)).build();
    }

    @Test
    void lenientWaitTimeoutUsesValidTokenAndAllWaitersShareTheEventualRefresh() throws Exception {
        MutableClock clock = new MutableClock();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            int attempt = calls.incrementAndGet();
            if (attempt > 1) {
                started.countDown();
                try {
                    if (!release.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("test refresh timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return RefreshResult.builder("token-" + attempt).expiresAt(clock.now.plusSeconds(3600))
                    .staleTime(clock.now.plusSeconds(100)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.LENIENT).build();
        assertEquals("token-1", cache.get());
        clock.now = NOW.plusSeconds(1000);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            Future<String> owner = workers.submit(cache::get);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertEquals("token-1", workers.submit(cache::get).get(8, TimeUnit.SECONDS));
            Future<String> waiter = workers.submit(cache::get);
            release.countDown();
            assertEquals("token-2", owner.get(2, TimeUnit.SECONDS));
            assertEquals("token-2", waiter.get(2, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void interruptedFallbackRestoresCallerStatusWithoutInterruptingTheNextPoolTask() throws Exception {
        MutableClock clock = new MutableClock();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() ->
                RefreshResult.builder("old").staleTime(NOW.plusSeconds(60)).expiresAt(NOW.plusSeconds(3600)).build())
                .clock(clock).staleValueBehavior(StaleValueBehavior.LENIENT).build();
        assertEquals("old", cache.get());
        clock.now = NOW.plusSeconds(1800);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Thread previous = worker.submit(() -> {
                Thread.currentThread().interrupt();
                assertEquals("old", cache.get());
                assertTrue(Thread.currentThread().isInterrupted());
                return Thread.currentThread();
            }).get(5, TimeUnit.SECONDS);
            worker.submit(() -> {
                assertSame(previous, Thread.currentThread());
                assertFalse(Thread.currentThread().isInterrupted());
            }).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void coldWaitTimeoutKeepsConcurrencyTypeAndOwnerCanStillPublish() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            started.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test refresh timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return RefreshResult.builder("ready").build();
        }).build();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<String> owner = worker.submit(cache::get);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            ConcurrentOperationException timeout = assertThrows(ConcurrentOperationException.class, cache::get);
            assertEquals("RefreshTimeout", timeout.getErrorCode());
            release.countDown();
            assertEquals("ready", owner.get(2, TimeUnit.SECONDS));
            assertEquals("ready", cache.get());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void queuedPrefetchesShareTheFreshResultEvenIfItIsStillPrefetchDue() {
        MutableClock clock = new MutableClock();
        List<Runnable> jobs = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() ->
                result(calls.incrementAndGet() == 1 ? "initial" : "updated", false))
                .clock(clock).prefetchStrategy(jobs::add).build();
        assertEquals("initial", cache.get());
        clock.now = NOW.plusSeconds(1500);
        assertEquals("initial", cache.get());
        assertEquals("initial", cache.get());
        assertEquals(2, jobs.size());
        jobs.get(0).run();
        jobs.get(1).run();
        assertEquals(2, calls.get()); // Initial fetch plus one shared refresh.
        assertEquals("updated", cache.get());
    }

    @Test
    void changedButExpiredResultsDoNotSuppressAnotherRefresh() {
        MutableClock clock = new MutableClock();
        List<Runnable> jobs = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            return result(n == 1 ? "initial" : "expired", n > 1);
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT)
                .prefetchStrategy(jobs::add).build();
        cache.get();
        clock.now = NOW.plusSeconds(1500);
        cache.get();
        cache.get();
        assertEquals(2, jobs.size());
        jobs.get(0).run();
        jobs.get(1).run();
        assertEquals(3, calls.get());
        assertEquals("initial", cache.get()); // Invalid prefetch results never replace the still-valid value.
        clock.now = NOW.plusSeconds(10000);
        assertThrows(CacheException.class, cache::get);
    }

    @Test
    void failedRefreshDoesNotConsumeTheQueuedRetry() {
        MutableClock clock = new MutableClock();
        List<Runnable> jobs = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            if (n == 2) throw new IllegalStateException("synthetic endpoint failure");
            return result(n == 1 ? "initial" : "retried", false);
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT)
                .prefetchStrategy(jobs::add).build();
        cache.get();
        clock.now = NOW.plusSeconds(1500);
        cache.get();
        cache.get();
        assertEquals(2, jobs.size());
        assertDoesNotThrow(jobs.get(0)::run);
        jobs.get(1).run();
        assertEquals("retried", cache.get());
        assertEquals(3, calls.get());
    }

    @Test
    void deliveryRechecksAReplacementPublishedDuringTheOldDeadlineCheck() {
        Instant oldDeadline = NOW.plusSeconds(3600);
        Instant newDeadline = oldDeadline.plusSeconds(30);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            for (boolean replacementAlsoExpires : new boolean[]{false, true}) {
                AtomicReference<Instant> now = new AtomicReference<>(NOW);
                AtomicReference<Runnable> queuedRefresh = new AtomicReference<>();
                Clock clock = org.mockito.Mockito.mock(Clock.class);
                org.mockito.Mockito.when(clock.instant()).thenAnswer(invocation -> {
                    Runnable refresh = queuedRefresh.getAndSet(null);
                    if (refresh != null) {
                        // The reader has selected the old value and is sampling its delivery time.
                        now.set(oldDeadline);
                        worker.submit(refresh).get(5, TimeUnit.SECONDS);
                        if (replacementAlsoExpires) now.set(newDeadline);
                    }
                    return now.get();
                });
                AtomicInteger calls = new AtomicInteger();
                CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
                    if (calls.incrementAndGet() == 1) return result("old", false);
                    return RefreshResult.builder("new").expiresAt(newDeadline).build();
                }).clock(clock).prefetchStrategy(queuedRefresh::set)
                        .staleValueBehavior(StaleValueBehavior.STRICT).build();

                assertEquals("old", cache.get());
                now.set(NOW.plusSeconds(1500));
                if (replacementAlsoExpires) {
                    assertThrows(CacheException.class, cache::get);
                } else {
                    assertEquals("new", cache.get());
                }
                assertEquals(2, calls.get());
            }
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void twentyMinuteTokenPrefetchesAndWaitsBeforeHardExpiry() {
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        Clock clock = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return now.get(); }
        };
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("synthetic failure");
            return RefreshResult.builder("valid").expiresAt(NOW.plusSeconds(1200))
                    .staleTime(NOW.plusSeconds(960)).prefetchTime(NOW.plusSeconds(800)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        assertEquals("valid", cache.get());
        now.set(NOW.plusSeconds(959));
        assertEquals("valid", cache.get());
        assertEquals(2, calls.get()); // Prefetch failure; current value can still be delivered.
        now.set(NOW.plusSeconds(1199));
        assertThrows(CacheException.class, cache::get); // Blocking stage, STRICT policy.
        now.set(NOW.plusSeconds(1200));
        assertThrows(CacheException.class, cache::get);
    }
    @Test void fetchedPrefetchDueValueDoesNotRefetchUntilStaleAndFailureStillRetries() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        CachedResultSupplier<String> cache = new CachedResultSupplier.Builder<>(() -> {
            int n = calls.incrementAndGet();
            if (n > 2) throw new IllegalStateException("synthetic failure");
            return RefreshResult.builder("value-" + n).expiresAt(NOW.plusSeconds(3600))
                    .staleTime(NOW.plusSeconds(3600)).prefetchTime(NOW.minusSeconds(1000)).build();
        }).clock(clock).staleValueBehavior(StaleValueBehavior.STRICT).build();
        for (int i = 0; i < 100; i++) assertEquals("value-1", cache.get());
        assertEquals(1, calls.get());
        clock.now = NOW.plusSeconds(3600);
        assertThrows(CacheException.class, cache::get); // A stale/expired value always refreshes despite the marker.
        assertEquals(2, calls.get());
        assertThrows(CacheException.class, cache::get);
        assertEquals(3, calls.get());
        assertThrows(CacheException.class, cache::get);
        assertEquals(4, calls.get());
    }

    private static final class MutableClock extends Clock {
        private Instant now = NOW;
        public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }

}

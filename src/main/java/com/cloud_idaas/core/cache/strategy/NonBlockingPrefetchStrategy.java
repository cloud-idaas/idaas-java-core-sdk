package com.cloud_idaas.core.cache.strategy;

import com.cloud_idaas.core.cache.PrefetchStrategy;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.internal.RefreshWarning;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.concurrent.TimeUnit.SECONDS;

/**
 * NonBlocking strategy implementation
 * Non-blocking strategy: Uses a background thread pool to asynchronously update the cache
 */
public class NonBlockingPrefetchStrategy implements PrefetchStrategy {

    private static final int MAX_CONCURRENT_REFRESHES = 100;

    private static final Semaphore CONCURRENT_REFRESH_LEASES = new Semaphore(MAX_CONCURRENT_REFRESHES);

    private static final RefreshWarning CAPACITY_WARNING = RefreshWarning.forClass(NonBlockingPrefetchStrategy.class,
            "Background refresh capacity reached");
    private static final RefreshWarning SUBMISSION_WARNING = RefreshWarning.forClass(NonBlockingPrefetchStrategy.class,
            "Background refresh submission failed");
    private static final RefreshWarning EXECUTION_WARNING = RefreshWarning.forClass(NonBlockingPrefetchStrategy.class,
            "Background credential refresh failed");

    /**
     * Global executor service for all NonBlocking instances
     */
    private static final ThreadPoolExecutor EXECUTOR = createExecutor(MAX_CONCURRENT_REFRESHES);

    static ThreadPoolExecutor createExecutor(int limit) {
        // A released lease can be acquired before its worker returns to the pool.
        // Allow every leased task to wait briefly for that handoff without blocking its caller.
        ThreadFactory threads = Executors.defaultThreadFactory();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(limit, limit, 60, SECONDS,
                new ArrayBlockingQueue<>(limit), task -> {
                    Thread thread = threads.newThread(task);
                    thread.setName("idaas-java-core-sdk-non-blocking-refresh-" + thread.getId());
                    // A fatal task error terminates its worker. Report only its safe diagnostic category.
                    thread.setUncaughtExceptionHandler((worker, failure) -> EXECUTION_WARNING.report(failure));
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private final AtomicBoolean currentlyPrefetching = new AtomicBoolean(false);

    private final ExecutorService executor;

    public NonBlockingPrefetchStrategy() {
        this(EXECUTOR);
    }

    NonBlockingPrefetchStrategy(ExecutorService executor) {
        this.executor = executor;
    }

    @Override
    public void prefetch(Runnable valueUpdater) {
        if (!CONCURRENT_REFRESH_LEASES.tryAcquire()) {
            CAPACITY_WARNING.report(null);
            return;
        }

        if (currentlyPrefetching.compareAndSet(false, true)) {
            boolean submitted = false;
            try {
                List<String> sources = UserAgentContext.currentComponents();
                executor.execute(() -> {
                    try {
                        UserAgentContext.withComponents(sources, () -> {
                            valueUpdater.run();
                            return null;
                        });
                    } catch (RuntimeException failure) {
                        EXECUTION_WARNING.report(failure);
                    } finally {
                        currentlyPrefetching.set(false);
                        CONCURRENT_REFRESH_LEASES.release();
                    }
                });
                submitted = true;
            } catch (RuntimeException | LinkageError failure) {
                SUBMISSION_WARNING.report(failure);
            } finally {
                if (!submitted) {
                    currentlyPrefetching.set(false);
                    CONCURRENT_REFRESH_LEASES.release();
                }
            }
        } else {
            CONCURRENT_REFRESH_LEASES.release();
        }
    }
}

package com.cloud_idaas.core.cache.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NonBlockingPrefetchStrategy 单元测试
 */
class NonBlockingPrefetchStrategyTest {

    private NonBlockingPrefetchStrategy strategy;

    @BeforeEach
    void setUp() {
        strategy = new NonBlockingPrefetchStrategy();
    }

    @AfterEach
    void tearDown() throws Exception {
        strategy.close();
    }

    @Test
    void acceptsNewlyLeasedRefreshWhilePreviousWorkerFinishes() throws Exception {
        ThreadPoolExecutor pool = NonBlockingPrefetchStrategy.createExecutor(1);
        CountDownLatch workFinished = new CountDownLatch(1);
        CountDownLatch returnWorker = new CountDownLatch(1);
        CountDownLatch nextRan = new CountDownLatch(1);
        FutureTask<Void> finishingTask = new FutureTask<Void>(() -> null) {
            @Override
            protected void done() {
                // The refresh has returned its lease, but submit's wrapper still holds the only worker.
                workFinished.countDown();
                try {
                    returnWorker.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            pool.execute(finishingTask);
            assertTrue(workFinished.await(5, TimeUnit.SECONDS));
            pool.execute(nextRan::countDown);
            assertEquals(1, nextRan.getCount());
            returnWorker.countDown();
            assertTrue(nextRan.await(5, TimeUnit.SECONDS));
        } finally {
            returnWorker.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void submissionFailureDoesNotEscapeAndTheSameStrategyCanRetry() {
        ExecutorService executor = org.mockito.Mockito.mock(ExecutorService.class);
        AtomicInteger ran = new AtomicInteger();
        org.mockito.Mockito.doThrow(new SecurityException("worker creation denied"))
                .doThrow(new NoClassDefFoundError("worker initialization failed"))
                .doThrow(new OutOfMemoryError("synthetic fatal error"))
                .doAnswer(invocation -> {
                    invocation.<Runnable>getArgument(0).run();
                    return null;
                }).when(executor).execute(org.mockito.ArgumentMatchers.any(Runnable.class));
        NonBlockingPrefetchStrategy local = new NonBlockingPrefetchStrategy(executor);
        assertDoesNotThrow(() -> local.prefetch(ran::incrementAndGet));
        assertDoesNotThrow(() -> local.prefetch(ran::incrementAndGet));
        assertThrows(OutOfMemoryError.class, () -> local.prefetch(ran::incrementAndGet));
        assertEquals(0, ran.get());
        local.prefetch(ran::incrementAndGet);
        assertEquals(1, ran.get());
    }

    @Test
    void fatalTaskReleasesItsLeaseAndIsolatesDiagnosticsFromTheNextWorker() throws Exception {
        ThreadPoolExecutor pool = NonBlockingPrefetchStrategy.createExecutor(1);
        NonBlockingPrefetchStrategy local = new NonBlockingPrefetchStrategy(pool);
        java.util.concurrent.CompletableFuture<String> first = new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<String> replacement = new java.util.concurrent.CompletableFuture<>();
        try {
            local.prefetch(() -> {
                first.complete(Thread.currentThread().getName());
                throw new AssertionError("private-source-error");
            });
            String firstName = first.get(5, TimeUnit.SECONDS);
            // This barrier completes only after the failed task has left the one-worker pool.
            pool.submit(() -> {}).get(5, TimeUnit.SECONDS);
            local.prefetch(() -> replacement.complete(Thread.currentThread().getName()));
            assertTrue(firstName.startsWith("idaas-java-core-sdk-non-blocking-refresh-"));
            assertNotEquals(firstName, replacement.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================== 基本功能测试 ====================

    @Test
    @DisplayName("prefetch: 应异步执行传入的 Runnable")
    void prefetch_ShouldExecuteRunnableAsynchronously() throws InterruptedException {
        AtomicInteger counter = new AtomicInteger(0);
        AtomicBoolean daemon = new AtomicBoolean();
        CountDownLatch latch = new CountDownLatch(1);

        strategy.prefetch(() -> {
            daemon.set(Thread.currentThread().isDaemon());
            counter.incrementAndGet();
            latch.countDown();
        });

        // 等待异步执行完成
        boolean completed = latch.await(5, TimeUnit.SECONDS);
        assertTrue(completed, "异步任务应在超时前完成");
        assertTrue(daemon.get(), "空闲的刷新线程不应阻止 JVM 退出");
        assertEquals(1, counter.get());
    }

    @Test
    @DisplayName("prefetch: 多次顺序调用应每次都执行")
    void prefetch_MultipleSequentialCalls_ShouldExecuteEachTime() throws InterruptedException {
        AtomicInteger counter = new AtomicInteger(0);

        for (int i = 0; i < 3; i++) {
            CountDownLatch latch = new CountDownLatch(1);
            strategy.prefetch(() -> {
                counter.incrementAndGet();
                latch.countDown();
            });
            assertTrue(latch.await(5, TimeUnit.SECONDS), "任务 " + (i + 1) + " 应完成");
        }

        assertEquals(3, counter.get());
    }

    @Test
    @DisplayName("prefetch: Runnable 抛出异常后应能继续执行后续调用")
    void prefetch_AfterException_ShouldContinueToWork() throws InterruptedException {
        AtomicInteger counter = new AtomicInteger(0);

        // 第一次调用抛出异常
        CountDownLatch latch1 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            latch1.countDown();
            throw new RuntimeException("Test exception");
        });
        assertTrue(latch1.await(5, TimeUnit.SECONDS));

        // 等待确保异常处理完成
        Thread.sleep(100);

        // 后续调用应正常执行
        CountDownLatch latch2 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            counter.incrementAndGet();
            latch2.countDown();
        });
        assertTrue(latch2.await(5, TimeUnit.SECONDS));
        assertEquals(1, counter.get());
    }

    // ==================== 并发测试 ====================

    @Test
    @DisplayName("并发: 同时只有一个预取操作在执行")
    void concurrency_OnlyOnePrefetchAtATime() throws InterruptedException {
        AtomicInteger concurrentCount = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);
        int threadCount = 10;
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threadCount);
        CountDownLatch executionLatch = new CountDownLatch(1); // 只需一个任务执行

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    strategy.prefetch(() -> {
                        int current = concurrentCount.incrementAndGet();
                        maxConcurrent.updateAndGet(max -> Math.max(max, current));
                        try {
                            Thread.sleep(200);
                            executionLatch.countDown(); // 标记任务已执行
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        concurrentCount.decrementAndGet();
                    });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        // 启动所有线程
        startLatch.countDown();
        executionLatch.await(5, TimeUnit.SECONDS);
        endLatch.await(5, TimeUnit.SECONDS);
        executor.shutdown();

        // 此时 maxConcurrent 应为 1
        assertEquals(1, maxConcurrent.get());
    }


    @Test
    @DisplayName("并发: 第一个调用完成后，后续调用应能执行")
    void concurrency_AfterFirstCompletes_SubsequentCallsShouldExecute() throws InterruptedException {
        AtomicInteger executionCount = new AtomicInteger(0);

        // 第一次调用
        CountDownLatch latch1 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            executionCount.incrementAndGet();
            latch1.countDown();
        });
        assertTrue(latch1.await(5, TimeUnit.SECONDS));

        // 等待确保第一次调用完全完成
        Thread.sleep(100);

        // 第二次调用应该能执行
        CountDownLatch latch2 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            executionCount.incrementAndGet();
            latch2.countDown();
        });
        assertTrue(latch2.await(5, TimeUnit.SECONDS));
        assertEquals(2, executionCount.get());
    }

    // ==================== close 方法测试 ====================

    @Test
    @DisplayName("close: 调用 close 不应抛出异常")
    void close_ShouldNotThrowException() {
        assertDoesNotThrow(() -> strategy.close());
    }

    @Test
    @DisplayName("close: 多次调用 close 不应抛出异常")
    void close_MultipleCalls_ShouldNotThrowException() {
        assertDoesNotThrow(() -> {
            strategy.close();
            strategy.close();
            strategy.close();
        });
    }

    // ==================== 接口实现测试 ====================

    @Test
    @DisplayName("接口: 应实现 PrefetchStrategy 接口")
    void interface_ShouldImplementPrefetchStrategy() {
        assertTrue(strategy instanceof com.cloud_idaas.core.cache.PrefetchStrategy);
    }

    // ==================== 边界条件测试 ====================

    @Test
    @DisplayName("边界: Runnable 执行时间很短应正常工作")
    void boundary_QuickRunnable_ShouldWork() throws InterruptedException {
        AtomicInteger counter = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(1);

        strategy.prefetch(() -> {
            counter.incrementAndGet();
            latch.countDown();
        });

        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals(1, counter.get());
    }

    @Test
    @DisplayName("边界: Runnable 为空操作应正常工作")
    void boundary_NoOpRunnable_ShouldWork() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);

        strategy.prefetch(latch::countDown);

        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("边界: 新实例应能正常工作")
    void boundary_NewInstance_ShouldWork() throws InterruptedException {
        NonBlockingPrefetchStrategy newStrategy = new NonBlockingPrefetchStrategy();
        AtomicInteger counter = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(1);

        try {
            newStrategy.prefetch(() -> {
                counter.incrementAndGet();
                latch.countDown();
            });

            assertTrue(latch.await(5, TimeUnit.SECONDS));
            assertEquals(1, counter.get());
        } finally {
            newStrategy.close();
        }
    }

    // ==================== 非阻塞特性测试 ====================

    @Test
    @DisplayName("非阻塞: prefetch 方法应立即返回")
    void nonBlocking_PrefetchShouldReturnImmediately() throws Exception {
        ExecutorService caller = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try {
            java.util.concurrent.Future<?> submission = caller.submit(() -> strategy.prefetch(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    finished.countDown();
                }
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            submission.get(5, TimeUnit.SECONDS);
            assertEquals(1, finished.getCount());
        } finally {
            release.countDown();
            caller.shutdownNow();
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS));
    }

    // ==================== 状态重置测试 ====================

    @Test
    @DisplayName("状态: 异常后状态应正确重置")
    void state_AfterException_ShouldResetCorrectly() throws InterruptedException {
        AtomicInteger counter = new AtomicInteger(0);

        // 第一次调用抛出异常
        CountDownLatch latch1 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            latch1.countDown();
            throw new RuntimeException("Test exception");
        });
        assertTrue(latch1.await(5, TimeUnit.SECONDS));

        // 等待确保异常处理完成
        Thread.sleep(200);

        // 状态应该已重置，第二次调用应能执行
        CountDownLatch latch2 = new CountDownLatch(1);
        strategy.prefetch(() -> {
            counter.incrementAndGet();
            latch2.countDown();
        });
        assertTrue(latch2.await(5, TimeUnit.SECONDS));
        assertEquals(1, counter.get());
    }

    // ==================== 多实例测试 ====================

    @Test
    @DisplayName("多实例: 多个策略实例应独立工作")
    void multipleInstances_ShouldWorkIndependently() throws InterruptedException {
        NonBlockingPrefetchStrategy strategy1 = new NonBlockingPrefetchStrategy();
        NonBlockingPrefetchStrategy strategy2 = new NonBlockingPrefetchStrategy();

        try {
            AtomicInteger counter1 = new AtomicInteger(0);
            AtomicInteger counter2 = new AtomicInteger(0);
            CountDownLatch latch1 = new CountDownLatch(1);
            CountDownLatch latch2 = new CountDownLatch(1);

            strategy1.prefetch(() -> {
                counter1.incrementAndGet();
                latch1.countDown();
            });
            strategy2.prefetch(() -> {
                counter2.incrementAndGet();
                latch2.countDown();
            });

            assertTrue(latch1.await(5, TimeUnit.SECONDS));
            assertTrue(latch2.await(5, TimeUnit.SECONDS));
            assertEquals(1, counter1.get());
            assertEquals(1, counter2.get());
        } finally {
            strategy1.close();
            strategy2.close();
        }
    }
}

package com.cloud_idaas.core.internal;

import com.cloud_idaas.core.exception.CacheException;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

class RefreshWarningTest {
    @Test
    void safeHttpStatusIsUsefulWithoutMessagesAndLoggingLinkageFailuresAreIsolated() {
        Logger logger = mock(Logger.class);
        RefreshWarning first = new RefreshWarning(logger, "waiting failed");
        doThrow(new AbstractMethodError("incompatible binding")).when(logger).warn("{} ({})", "waiting failed", "HTTP 429");
        first.report(new com.cloud_idaas.core.exception.ClientException(429, "secret", "private-response", "id"));
        RefreshWarning second = new RefreshWarning(logger, "refresh failed");
        second.report(new com.cloud_idaas.core.exception.ServerException(503, "secret", "private-response", "id"));
        verify(logger).warn("{} ({})", "waiting failed", "HTTP 429");
        verify(logger).warn("{} ({})", "refresh failed", "HTTP 503");
        verifyNoMoreInteractions(logger);
    }

    @Test
    void incompatibleBindingDuringLoggerLookupDoesNotBreakTheCaller() {
        RefreshWarning warning = new RefreshWarning(() -> { throw new NoClassDefFoundError("backend"); },
                "refresh failed", System::nanoTime);
        assertDoesNotThrow(() -> warning.report(null));
    }

    @Test
    void unknownFailuresDoNotExposeTheirTypeOrInvokeUserMethods() {
        Logger logger = mock(Logger.class);
        RuntimeException privateFailure = new RuntimeException() {
            @Override public String getMessage() { throw new AssertionError("must not inspect message"); }
            @Override public synchronized Throwable getCause() { throw new AssertionError("must not inspect cause"); }
            @Override public String toString() { throw new AssertionError("must not format exception"); }
        };
        new RefreshWarning(logger, "refresh failed").report(privateFailure);
        verify(logger).warn("{} ({})", "refresh failed", "OtherFailure");
        verifyNoMoreInteractions(logger);
    }

    @Test
    void concurrentFailuresLogOnlyTheExceptionTypeAndOnlyOncePerMinute() {
        Logger logger = mock(Logger.class);
        AtomicLong now = new AtomicLong(-42);
        RefreshWarning warning = new RefreshWarning(logger, "refresh failed", now::get);
        RuntimeException failure = new CacheException(new IllegalStateException("synthetic-token"));
        IntStream.range(0, 32).parallel().forEach(i -> warning.report(failure));
        now.addAndGet(TimeUnit.MINUTES.toNanos(1) - 1);
        warning.report(failure);
        verify(logger).warn("{} ({})", "refresh failed", "IllegalStateException");
        now.incrementAndGet();
        warning.report(failure);
        verify(logger, times(2)).warn("{} ({})", "refresh failed", "IllegalStateException");
        verifyNoMoreInteractions(logger);
    }
}

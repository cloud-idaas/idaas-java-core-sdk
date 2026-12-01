package com.cloud_idaas.core.internal;

import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.ConcurrentOperationException;
import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.exception.HttpException;
import com.cloud_idaas.core.exception.ServerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Internal refresh diagnostic. Emit at most one warning per event per minute across SDK instances. */
public final class RefreshWarning {
    private static final List<Class<?>> KNOWN_FAILURES = Arrays.asList(CacheException.class, ClientException.class,
            ConcurrentOperationException.class, ConfigException.class, CredentialException.class, HttpException.class,
            ServerException.class, InterruptedException.class, IllegalStateException.class, IllegalArgumentException.class,
            RejectedExecutionException.class, SecurityException.class);

    private final Supplier<Logger> logger;
    private final String event;
    private final LongSupplier nanoTime;
    private final AtomicLong nextWarning;

    public RefreshWarning(Logger logger, String event) {
        this(logger, event, System::nanoTime);
    }

    RefreshWarning(Logger logger, String event, LongSupplier nanoTime) {
        this(() -> logger, event, nanoTime);
    }

    public static RefreshWarning forClass(Class<?> source, String event) {
        return new RefreshWarning(() -> LoggerFactory.getLogger(source), event, System::nanoTime);
    }

    RefreshWarning(Supplier<Logger> logger, String event, LongSupplier nanoTime) {
        this.logger = logger;
        this.event = event;
        this.nanoTime = nanoTime;
        this.nextWarning = new AtomicLong(nanoTime.getAsLong());
    }

    public void report(Throwable failure) {
        long next = nextWarning.get();
        long now = nanoTime.getAsLong();
        if (now - next < 0 || !nextWarning.compareAndSet(next, now + TimeUnit.MINUTES.toNanos(1))) return;
        try {
            Logger target = logger.get();
            if (failure == null) {
                target.warn(event);
            } else {
                target.warn("{} ({})", event, category(failure));
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A failing application logging backend must not interrupt credential delivery.
        }
    }

    private static String category(Throwable failure) {
        // Only an exact SDK wrapper can safely expose its cause without calling user code.
        if (failure.getClass() == CacheException.class && failure.getCause() != null) failure = failure.getCause();
        Class<?> type = failure.getClass();
        if (type == ClientException.class || type == ServerException.class) {
            int status = type == ClientException.class ? ((ClientException) failure).getStatusCode()
                    : ((ServerException) failure).getStatusCode();
            if (status >= 100 && status <= 599) return "HTTP " + status;
        }
        return KNOWN_FAILURES.contains(type) ? type.getSimpleName() : "OtherFailure";
    }
}

package com.cloud_idaas.core.implementation;

import com.cloud_idaas.core.cache.CachedResultSupplier;
import com.cloud_idaas.core.cache.PrefetchStrategy;
import com.cloud_idaas.core.cache.RefreshResult;
import com.cloud_idaas.core.cache.StaleValueBehavior;
import com.cloud_idaas.core.cache.strategy.NonBlockingPrefetchStrategy;
import com.cloud_idaas.core.cache.strategy.OneCallerBlocksPrefetchStrategy;
import com.cloud_idaas.core.provider.RefreshCredentialProvider;

import java.util.function.Supplier;
import java.time.Clock;

public abstract class AbstractRefreshedCredentialProvider<T> implements RefreshCredentialProvider<T> {

    protected transient final CachedResultSupplier<T> cachedResultSupplier;

    protected final Clock clock;
    private final boolean asyncCredentialUpdateEnabled;

    protected AbstractRefreshedCredentialProvider(BuilderImpl<?, ?> builder) {
        this.clock = java.util.Objects.requireNonNull(builder.clock, "clock");
        this.asyncCredentialUpdateEnabled = builder.asyncCredentialUpdateEnabled;
        PrefetchStrategy prefetchStrategy = this.asyncCredentialUpdateEnabled ? new NonBlockingPrefetchStrategy() : new OneCallerBlocksPrefetchStrategy();
        Supplier<RefreshResult<T>> refreshTokenCallable = this::refreshCredential;
        this.cachedResultSupplier = new CachedResultSupplier.Builder<>(refreshTokenCallable)
                .staleValueBehavior(builder.staleValueBehavior)
                .clock(clock)
                .prefetchStrategy(prefetchStrategy)
                .build();
    }

    public boolean isAsyncCredentialUpdateEnabled() {
        return asyncCredentialUpdateEnabled;
    }

    public CachedResultSupplier<T> getCachedResultSupplier() {
        return cachedResultSupplier;
    }

    public interface Builder<ProviderT extends AbstractRefreshedCredentialProvider, BuilderT extends Builder<ProviderT, BuilderT>> {

        BuilderT asyncCredentialUpdateEnabled(boolean asyncCredentialUpdateEnabled);

        ProviderT build();
    }

    protected abstract static class BuilderImpl<ProviderT extends AbstractRefreshedCredentialProvider, BuilderT extends Builder<ProviderT, BuilderT>>
            implements Builder<ProviderT, BuilderT> {

        protected Clock clock = Clock.systemUTC();

        protected BuilderT withClock(Clock value) {
            if (value == null) throw new IllegalArgumentException("clock cannot be null");
            this.clock = value;
            return (BuilderT) this;
        }

        boolean asyncCredentialUpdateEnabled = false;
        StaleValueBehavior staleValueBehavior = StaleValueBehavior.STRICT;

        protected BuilderImpl() {
        }

        @Override
        public BuilderT asyncCredentialUpdateEnabled(boolean asyncCredentialUpdateEnabled) {
            this.asyncCredentialUpdateEnabled = asyncCredentialUpdateEnabled;
            return (BuilderT) this;
        }

        public BuilderT staleValueBehavior(StaleValueBehavior staleValueBehavior) {
            this.staleValueBehavior = java.util.Objects.requireNonNull(staleValueBehavior, "staleValueBehavior");
            return (BuilderT) this;
        }
    }


}

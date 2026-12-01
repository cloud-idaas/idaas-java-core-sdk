package com.cloud_idaas.core.factory;

import com.cloud_idaas.core.config.IDaaSClientConfig;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.provider.PluginCredentialRequest;
import com.cloud_idaas.core.util.PluginCredentialProviderUtil;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Identity visible through the legacy static getters while a plugin handles a request. */
final class PluginIdentityScope {
    private static final ThreadLocal<IDaaSClientConfig> LOCAL = new ThreadLocal<>();
    private static final Map<IDaaSClientConfig, Integer> ACTIVE = new IdentityHashMap<>();

    private PluginIdentityScope() {}

    static IDaaSClientConfig boundIdentity() {
        return LOCAL.get();
    }

    static IDaaSTokenResponse invoke(IDaaSClientConfig identity, String name, String scope) {
        Objects.requireNonNull(identity, "plugin identity");
        // A plugin callback may read static getters on an existing, unbound worker.
        synchronized (ACTIVE) {
            ACTIVE.merge(identity, 1, Integer::sum);
        }
        try {
            return withLocalIdentity(identity, () -> PluginCredentialProviderUtil.getPluginCredentialProvider(name)
                    .getCredentialForRequest(new PluginCredentialRequest(scope, identity)));
        } finally {
            synchronized (ACTIVE) {
                ACTIVE.compute(identity, (key, count) -> count == 1 ? null : count - 1);
            }
        }
    }

    static <T> Supplier<T> bindTask(Supplier<T> task) {
        Objects.requireNonNull(task, "task");
        IDaaSClientConfig identity = LOCAL.get();
        if (identity == null) {
            throw new ConfigException("MissingPluginIdentity", "Bind the task inside the plugin callback");
        }
        // An explicitly bound task owns its thread-local context. Further worker tasks must bind in turn.
        return UserAgentContext.bind(() -> withLocalIdentity(identity, task));
    }

    private static <T> T withLocalIdentity(IDaaSClientConfig identity, Supplier<T> task) {
        IDaaSClientConfig previous = LOCAL.get();
        try {
            LOCAL.set(identity);
            return task.get();
        } finally {
            if (previous == null) LOCAL.remove();
            else LOCAL.set(previous);
        }
    }

    static IDaaSClientConfig identityForRead(IDaaSClientConfig current) {
        IDaaSClientConfig local = LOCAL.get();
        if (local != null) {
            return local;
        }
        synchronized (ACTIVE) {
            // An existing executor thread carries no caller context. It may read the
            // factory identity only when every active callback agrees with that identity.
            if (!ACTIVE.isEmpty() && (ACTIVE.size() != 1 || !ACTIVE.containsKey(current))) {
                throw new ConfigException("AmbiguousPluginIdentity",
                        "Capture identity values on the plugin callback thread before delegating work");
            }
        }
        return current;
    }
}

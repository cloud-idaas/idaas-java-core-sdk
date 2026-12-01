package com.cloud_idaas.core.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/** Components participating in the current request. Credentials remain cached independently of this metadata. */
public final class UserAgentContext {
    private static final ThreadLocal<List<String>> CURRENT = new ThreadLocal<>();

    private UserAgentContext() {}

    /** Returns an immutable snapshot suitable for explicit hand-off to worker threads. */
    public static List<String> currentComponents() {
        List<String> current = CURRENT.get();
        return current == null ? Collections.emptyList() : current;
    }

    /** Runs an operation with its callers' components followed by additional repository-name/version entries. */
    public static <T> T withComponents(Collection<String> components, Supplier<T> operation) {
        Objects.requireNonNull(operation, "operation");
        Set<String> merged = new LinkedHashSet<>(currentComponents());
        for (String component : Objects.requireNonNull(components, "components")) {
            UserAgentConfig.validateComponent(component);
            merged.add(component);
        }
        return withSnapshot(Collections.unmodifiableList(new ArrayList<>(merged)), operation);
    }

    /** Captures the current components and temporarily installs exactly that snapshot when the task runs. */
    public static <T> Supplier<T> bind(Supplier<T> task) {
        Objects.requireNonNull(task, "task");
        List<String> snapshot = currentComponents();
        return () -> withSnapshot(snapshot, task);
    }

    private static <T> T withSnapshot(List<String> snapshot, Supplier<T> operation) {
        List<String> previous = CURRENT.get();
        try {
            CURRENT.set(snapshot);
            return operation.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }
}

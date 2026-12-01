package com.cloud_idaas.core.config;

import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.domain.constants.ErrorCode;
import java.io.InputStream;
import java.io.Serializable;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public class UserAgentConfig implements Serializable {
    private static final long serialVersionUID = -4938854887261940034L;
    private static final HttpConfiguration DEFAULT = new HttpConfiguration();
    private static final Pattern PRODUCT = Pattern.compile("[a-z0-9][a-z0-9.-]*/[A-Za-z0-9._+-]+");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z0-9._+-]{1,255}");
    private static final String CORE = "idaas-java-core-sdk/" + resourceVersion(UserAgentConfig.class,
            "/com/cloud_idaas/core/sdk-version.properties", "core.version");

    private static final String JAVA = "Java/" + property("java.version");
    private static final String OS = "OS(" + property("os.name") + "; " + property("os.arch") + ")";

    /** Formats one component from its own packaged version resource (property "version"). */
    public static String component(Class<?> owner, String resource, String repository) {
        if (repository == null || !repository.matches("[a-z0-9][a-z0-9.-]*")) {
            throw new IllegalArgumentException("Invalid User-Agent repository name");
        }
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(resource, "resource");
        return repository + "/" + resourceVersion(owner, resource, "version");
    }

    private static String resourceVersion(Class<?> owner, String resource, String property) {
        Properties props = new Properties();
        try (InputStream input = owner.getResourceAsStream(resource)) {
            if (input != null) {
                props.load(input);
                String version = props.getProperty(property, "");
                if (version.matches("[A-Za-z0-9._+-]+")) return version;
            }
        } catch (IOException | RuntimeException ignored) {
            // A missing build resource must not prevent authentication.
        }
        return "unknown";
    }

    private static String property(String name) {
        try {
            String value = System.getProperty(name);
            if (value != null && value.matches("[A-Za-z0-9 ._+-]+")) return value;
        } catch (SecurityException ignored) {
            // Optional diagnostics.
        }
        return "unknown";
    }

    static String safeHostname(String value) {
        return value != null && value.matches("[A-Za-z0-9._-]{1,255}") ? value : null;
    }

    private static class LocalHost {
        static final String NAME = read();

        private static String read() {
            Process process = null;
            try {
                for (String variable : new String[]{"HOSTNAME", "COMPUTERNAME"}) {
                    String name = safeHostname(System.getenv(variable));
                    if (name != null) return name;
                }
                // The OS hostname utility reads the kernel name without a DNS lookup.
                process = new ProcessBuilder("/bin/hostname").redirectErrorStream(true).start();
                if (!process.waitFor(250, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return null;
                try (BufferedReader stdout = new BufferedReader(new InputStreamReader(
                        process.getInputStream(), StandardCharsets.US_ASCII))) {
                    return safeHostname(stdout.readLine());
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | SecurityException ignored) {
                // Optional diagnostics in restricted runtimes.
            } finally {
                if (process != null) process.destroyForcibly();
            }
            return null;
        }
    }

    public static String getUserAgentMessage() {
        return getUserAgentMessage(DEFAULT);
    }

    /** Builds the Core UA using the supplied hostname and application settings. */
    public static String getUserAgentMessage(HttpConfiguration configuration) {
        return compose(configuration, null, Collections.emptyList());
    }

    /**
     * Builds a single UA in caller-supplied component order. Null settings use the defaults
     * and null components indicate a direct Core request. Invalid explicit values cause
     * IllegalArgumentException here; factory configuration reports ConfigException with code InvalidUserAgent.
     */
    public static String compose(HttpConfiguration config, String officialUserAgent, Collection<String> components) {
        if (config == null) config = DEFAULT;
        if (components == null) components = Collections.emptyList();
        String override = config.getUserAgentOverride();
        if (override != null) {
            validateHeaderValue(override);
            return override;
        }
        String prefix = officialUserAgent == null ? "" : officialUserAgent;
        if (!prefix.isEmpty()) validateHeaderValue(prefix);
        Set<String> products = new LinkedHashSet<>();
        products.add(CORE);
        for (String component : components) {
            validateComponent(component);
            products.add(component);
        }
        products.add(JAVA);
        products.add(OS);
        if (config.getUserAgentHostnameEnabled()) {
            String hostname = config.getUserAgentHostname();
            field(products, "hostname", hostname == null || hostname.isEmpty() ? LocalHost.NAME : hostname);
        }
        field(products, "app", config.getUserAgentApplicationName());
        field(products, "app-version", config.getUserAgentApplicationVersion());
        field(products, "deployment", config.getUserAgentDeploymentEnvironment());
        StringBuilder result = new StringBuilder(prefix);
        for (String product : products) {
            if (result.length() > 0 && result.charAt(result.length() - 1) != ' ') result.append(' ');
            result.append(product);
        }
        return result.toString();
    }

    static void validateComponent(String value) {
        if (value == null || !PRODUCT.matcher(value).matches()) {
            throw new IllegalArgumentException("Expected repository-name/version User-Agent component");
        }
    }

    static void validateConfiguration(HttpConfiguration config) {
        try {
            if (config.getUserAgentOverride() != null) validateHeaderValue(config.getUserAgentOverride());
            validateField("hostname", config.getUserAgentHostname());
            validateField("app", config.getUserAgentApplicationName());
            validateField("app-version", config.getUserAgentApplicationVersion());
            validateField("deployment", config.getUserAgentDeploymentEnvironment());
        } catch (IllegalArgumentException invalid) {
            throw new ConfigException(ErrorCode.INVALID_USER_AGENT.getCode(), invalid.getMessage());
        }
    }

    private static void validateField(String label, String value) {
        if (value != null && !value.isEmpty() && !FIELD.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid User-Agent " + label);
        }
    }

    private static void field(Set<String> products, String label, String value) {
        if (value == null || value.isEmpty()) return;
        validateField(label, value);
        products.add(label + "/" + value);
    }

    /**
     * Builds the official SDK prefix before composing the request UA. The caller's optional
     * suffix must be safe even if the SDK generated an unusable runtime description.
     */
    public static String officialUserAgent(String generated, String suffix) {
        String base = isSafeHeaderValue(generated) ? generated : "";
        if (suffix == null || suffix.isEmpty()) return base;
        validateHeaderValue(suffix);
        return base.isEmpty() ? suffix : base + " " + suffix;
    }

    private static boolean isSafeHeaderValue(String value) {
        return value != null && !value.isEmpty() && value.chars().allMatch(c -> c >= 32 && c <= 126);
    }

    public static void validateHeaderValue(String value) {
        if (!isSafeHeaderValue(value)) {
            throw new IllegalArgumentException("Invalid User-Agent header value");
        }
    }
}


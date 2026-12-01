package com.cloud_idaas.core.cache;

/**
 * Enum for stale value behavior strategy
 * Defines how to handle stale values when cache refresh fails
 */
public enum StaleValueBehavior {
    /**
     * Strict mode: throws exception if refresh fails
     */
    STRICT,

    /**
     * Legacy fallback for generic values without a known expiration. Known hard expiry is enforced.
     */
    ALLOW,

    /** After a failed blocking refresh, reuse only a credential with a known, future expiry. */
    LENIENT
}

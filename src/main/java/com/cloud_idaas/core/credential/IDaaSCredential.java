package com.cloud_idaas.core.credential;

public interface IDaaSCredential {

    String getAccessToken();

    /**
     * when identity type is client, id token is empty.
     * @return id token
     */
    String getIdToken();

    /**
     * when identity type is client, refresh token is empty.
     * @return refresh token
     */
    String getRefreshToken();

    String getTokenType();

    String getIssuedTokenType();

    /** Scope granted by the server, or null if omitted. */
    default String getScope() { return null; }

    /** Original relative lifetime in seconds, or zero if unspecified. Use getExpiresAt() to check expiry. */
    default long getExpiresIn() { return 0; }

    /**
     * Conservative absolute expiry in Unix seconds. Zero means unspecified. An access token
     * needs a known future deadline before it can be scheduled with RefreshResult.forValidatedAccessToken.
     */
    default long getExpiresAt() { return 0; }
}

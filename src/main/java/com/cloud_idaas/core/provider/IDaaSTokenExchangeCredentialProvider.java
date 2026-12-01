package com.cloud_idaas.core.provider;

import com.cloud_idaas.core.credential.IDaaSCredential;

import java.util.Map;

public interface IDaaSTokenExchangeCredentialProvider {

    default String getIssuedToken(String accessToken, String tokenType, String requestedTokenType){
        IDaaSCredential credential = getCredential(accessToken, tokenType, requestedTokenType);
        if (credential == null) {
            return null;
        }
        return credential.getAccessToken();
    }

    /**
     * Exchanges the required subject_token and subject_token_type and optional paired actor fields.
     * Scope, audience, requested_token_type and service-specific fields use their OAuth form names.
     * Each call performs a new exchange using the provider's configured authentication method.
     * Omitting scope uses the provider's configured scope.
     * @param parameters OAuth form fields with nonblank names and values. The SDK copies this map.
     * @throws IllegalArgumentException if the map is null, fields are missing, or supplied fields conflict
     * @throws UnsupportedOperationException if a provider uses the default implementation
     */
    default IDaaSCredential exchange(Map<String, String> parameters) {
        throw new UnsupportedOperationException("This provider does not implement form-based token exchange");
    }

    IDaaSCredential getCredential(String accessToken, String tokenType, String requestedTokenType);
}

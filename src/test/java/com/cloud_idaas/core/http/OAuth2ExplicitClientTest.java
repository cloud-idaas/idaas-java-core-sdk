package com.cloud_idaas.core.http;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertEquals;

class OAuth2ExplicitClientTest {
    @Test
    void publicRefreshOmitsSensitiveJsonParserCauses() {
        HttpClient client = request -> new HttpResponse(200,
                "{\"access_token\":\"offline-token\",\"token_type\":\"Bearer\",\"expires_in\":\"offline-secret-marker\"}");
        com.cloud_idaas.core.implementation.IDaaSMachineCredentialProvider provider =
                com.cloud_idaas.core.implementation.IDaaSMachineCredentialProvider.IDaaSMachineCredentialProviderBuilder
                        .anIDaaSMachineCredentialProvider().clientId("client").scope("aud|read")
                        .authnMethod(com.cloud_idaas.core.util.TokenAuthnMethod.CLIENT_SECRET_POST)
                        .tokenEndpoint("https://token.invalid/token").clientSecretSupplier(() -> "secret")
                        .httpClient(client).build();
        com.cloud_idaas.core.exception.CredentialException failure =
                org.junit.jupiter.api.Assertions.assertThrows(com.cloud_idaas.core.exception.CredentialException.class,
                        provider::refreshCredential);
        org.junit.jupiter.api.Assertions.assertFalse(failure.getMessage().contains("offline-secret-marker"));
        org.junit.jupiter.api.Assertions.assertNull(failure.getCause());
    }

    @Test
    void basicCredentialsAlwaysUseRawUtf8() {
        String id = "客户端+%";
        String secret = "密钥:/+%";
        String expected = "Basic " + java.util.Base64.getEncoder().encodeToString(
                (id + ":" + secret).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        HttpClient client = request -> {
            assertEquals(java.util.Collections.singletonList(expected),
                    request.getHeaders().get("Authorization"));
            return new HttpResponse(200, "{\"access_token\":\"offline-token\",\"token_type\":\"Bearer\",\"expires_in\":3600}");
        };
        OAuth2TokenUtil.getTokenWithClientSecretBasic(id, secret, "https://token.invalid/token", "scope", client);

    }

    @Test
    void allMachineAuthenticationMethodsUseCallerClient() {
        AtomicInteger calls = new AtomicInteger();
        HttpClient client = request -> {
            calls.incrementAndGet();
            assertEquals("https://token.invalid/token", request.getUrl());
            return new HttpResponse(200, "{\"access_token\":\"offline-token\",\"token_type\":\"Bearer\",\"expires_in\":3600}");
        };
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithClientSecretBasic("client", "secret", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithClientSecretPost("client", "secret", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithClientAssertion("client", "assertion", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithPKCS7AttestedDocument("client", "afc", "document", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithOIDCFederatedCredential("client", "afc", "identity", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals("offline-token", OAuth2TokenUtil.getTokenWithPCA("client", "afc", "certificate", "chain", "assertion", "https://token.invalid/token", "scope", client).getAccessToken());
        assertEquals(6, calls.get());
    }
}

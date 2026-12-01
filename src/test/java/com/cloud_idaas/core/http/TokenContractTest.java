package com.cloud_idaas.core.http;

import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.credential.IDaaSCredential;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.domain.constants.OAuth2Constants;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.implementation.IDaaSMachineCredentialProvider;
import com.cloud_idaas.core.implementation.IDaaSMachineTokenExchangeCredentialProvider;
import com.cloud_idaas.core.provider.IDaaSTokenExchangeCredentialProvider;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TokenContractTest {
    private static final String ENDPOINT = "https://issuer.example.test/token";
    private static final String CLIENT = "客户端 +%";
    private static final String SECRET = "密钥:+/%=&";
    private static final String ACCESS = "{\"access_token\":\"opaque\",\"token_type\":\"bEaReR\",\"expires_in\":120,"
            + "\"issued_token_type\":\"" + OAuth2Constants.ACCESS_TOKEN_TYPE + "\"}";
    private static final String DELEGATION = "{\"access_token\":\"delegation\",\"token_type\":\"N_A\","
            + "\"issued_token_type\":\"urn:example:delegation\",\"scope\":\"narrower\"}";

    private static void withTransport(HttpClient client, Runnable test) {
        HttpConfiguration transport = new HttpConfiguration();
        transport.setHttpClient(client);
        HttpClientFactory.withInitializationHttpConfig(transport, test);
    }

    private static IDaaSMachineTokenExchangeCredentialProvider.IDaaSTokenExchangeCredentialProviderBuilder
            exchangeBuilder(TokenAuthnMethod method) {
        return IDaaSMachineTokenExchangeCredentialProvider.builder().clientId(CLIENT).authnMethod(method)
                .scope("default").tokenEndpoint(ENDPOINT);
    }

    private static Map<String, String> subject() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("subject_token", "initial");
        fields.put("subject_token_type", OAuth2Constants.ACCESS_TOKEN_TYPE);
        return fields;
    }

    @Test
    void basicUsesRawUtf8HeaderOnlyOnBothEntryPoints() {
        AtomicInteger calls = new AtomicInteger();
        withTransport(request -> {
            assertEquals("Basic " + Base64.getEncoder().encodeToString((CLIENT + ":" + SECRET)
                    .getBytes(StandardCharsets.UTF_8)), request.getHeaders().get("Authorization").get(0));
            assertFalse(request.getFormBody().containsKey("client_id"));
            assertFalse(request.getFormBody().containsKey("client_secret"));
            calls.incrementAndGet();
            return new HttpResponse(200, ACCESS);
        }, () -> {
            assertEquals("Bearer", OAuth2TokenUtil.getTokenWithClientSecretBasic(CLIENT, SECRET, ENDPOINT, "read").getTokenType());
            IDaaSCredential exchanged = exchangeBuilder(TokenAuthnMethod.CLIENT_SECRET_BASIC).clientSecretSupplier(() -> SECRET)
                    .build().getCredential("initial", OAuth2Constants.ACCESS_TOKEN_TYPE, null);
            assertEquals(OAuth2Constants.ACCESS_TOKEN_TYPE, exchanged.getIssuedTokenType());
            assertTrue(exchanged.getExpiresAt() > Instant.now().getEpochSecond());
            assertEquals(120, exchanged.getExpiresIn());
        });
        assertEquals(2, calls.get());
    }

    @Test
    void exchangeArgumentsIdentifyStandardFieldsWithoutEchoingExtensionNames() {
        IDaaSMachineTokenExchangeCredentialProvider provider = exchangeBuilder(TokenAuthnMethod.CLIENT_SECRET_POST).build();
        assertThrows(IllegalArgumentException.class, () -> provider.exchange(null));
        for (String key : Arrays.asList("client_secret", "scope", "sensitiveMarker")) {
            Map<String, String> fields = subject();
            fields.put(key, "");
            String message = assertThrows(IllegalArgumentException.class, () -> provider.exchange(fields)).getMessage();
            if (key.equals("sensitiveMarker")) assertFalse(message.contains(key));
            else assertTrue(message.contains(key));
        }
    }

    @Test
    void lowLevelExchangeOmitsAbsentOptionalFieldsAndRejectsBrokenPairs() {
        AtomicInteger calls = new AtomicInteger();
        withTransport(request -> {
            calls.incrementAndGet();
            assertFalse(request.getFormBody().containsKey("scope"));
            assertFalse(request.getFormBody().containsKey("actor_token_type"));
            return new HttpResponse(200, ACCESS);
        }, () -> {
            OAuth2TokenUtil.tokenExchangeWithClientSecretBasic(CLIENT, SECRET, "sub", "type", null, ENDPOINT, null, null, null);
            for (String[] invalid : Arrays.asList(new String[]{null, "type", null, null},
                    new String[]{"sub", " ", null, null}, new String[]{"sub", "type", "actor", null},
                    new String[]{"sub", "type", null, "actorType"})) {
                assertThrows(IllegalArgumentException.class, () -> OAuth2TokenUtil.tokenExchangeWithClientSecretBasic(
                        CLIENT, SECRET, invalid[0], invalid[1], null, ENDPOINT, null, invalid[2], invalid[3]));
            }
        });
        assertEquals(1, calls.get());
    }

    @Test
    void elapsedExpiryBeforeSchedulingKeepsCredentialErrorCategory() {
        Instant now = Instant.now();
        java.time.Clock clock = org.mockito.Mockito.mock(java.time.Clock.class);
        org.mockito.Mockito.when(clock.instant()).thenReturn(now, now, now.plusSeconds(2));
        IDaaSTokenResponse token = new IDaaSTokenResponse();
        token.setAccessToken("test");
        token.setExpiresIn(1);
        IDaaSMachineCredentialProvider machine = IDaaSMachineCredentialProvider.builder().clientId(CLIENT)
                .scope("scope").tokenEndpoint(ENDPOINT).authnMethod(TokenAuthnMethod.PLUGIN).pluginName("test")
                .clock(clock).pluginTokenLookup((plugin, scope) -> token).build();
        assertEquals("InvalidTokenResponse", assertThrows(CredentialException.class, machine::refreshCredential).getErrorCode());
    }

    @Test
    void refreshUsesTheSameFederationEvenIfASourceReconfiguresTheProvider() {
        IDaaSMachineCredentialProvider machine = IDaaSMachineCredentialProvider.builder().clientId(CLIENT)
                .scope("scope").tokenEndpoint(ENDPOINT).authnMethod(TokenAuthnMethod.OIDC)
                .applicationFederatedCredentialName("first").build();
        machine.setOidcTokenProvider(() -> {
            machine.setApplicationFederatedCredentialName("second");
            return "assertion";
        });
        AtomicInteger requests = new AtomicInteger();
        withTransport(request -> {
            assertEquals(Collections.singletonList(requests.incrementAndGet() == 1 ? "first" : "second"),
                    request.getFormBody().get("application_federated_credential_name"));
            return new HttpResponse(200, ACCESS);
        }, () -> { machine.refreshCredential(); machine.refreshCredential(); });
    }

    @Test
    void directBasicFormChecksClientIdBeforeUsingInjectedTransport() {
        AtomicInteger requests = new AtomicInteger();
        HttpClient transport = request -> {
            requests.incrementAndGet();
            assertEquals("Basic " + Base64.getEncoder().encodeToString((CLIENT + ":" + SECRET)
                    .getBytes(StandardCharsets.UTF_8)), request.getHeaders().get("Authorization").get(0));
            return new HttpResponse(200, ACCESS);
        };
        for (String id : Arrays.asList(null, "", "  ")) {
            assertEquals("ClientIdNotFound", assertThrows(CredentialException.class, () ->
                    OAuth2TokenUtil.postBasicTokenEndpoint(Collections.emptyMap(), ENDPOINT, id, SECRET, transport)).getErrorCode());
        }
        assertEquals(0, requests.get());
        assertEquals("opaque", OAuth2TokenUtil.postBasicTokenEndpoint(Collections.emptyMap(), ENDPOINT, CLIENT, SECRET, transport).getAccessToken());
        assertEquals(1, requests.get());
    }

    @Test
    void directBasicFormRejectsCredentialsInTheBodyBeforeSending() {
        withTransport(request -> { throw new AssertionError("Unexpected request"); }, () -> {
            for (String field : Arrays.asList("client_id", "client_secret", "client_assertion", "client_assertion_type")) {
                assertThrows(IllegalArgumentException.class, () -> OAuth2TokenUtil.postBasicTokenEndpoint(
                        Collections.singletonMap(field, Collections.singletonList("conflicting")), ENDPOINT, CLIENT, SECRET));
            }
        });
    }

    @Test
    void missingSecretsFailBeforeSendingOnBothCredentialProviders() {
        withTransport(request -> { throw new AssertionError("Unexpected request"); }, () -> {
            for (TokenAuthnMethod method : Arrays.asList(TokenAuthnMethod.CLIENT_SECRET_BASIC, TokenAuthnMethod.CLIENT_SECRET_POST)) {
                for (String missing : Arrays.asList(null, "", "  ")) {
                    IDaaSMachineCredentialProvider machine = IDaaSMachineCredentialProvider.builder().clientId(CLIENT)
                            .tokenEndpoint(ENDPOINT).authnMethod(method).scope("read").clientSecretSupplier(() -> missing).build();
                    assertEquals("ClientSecretNotFound", assertThrows(CredentialException.class,
                            machine::refreshCredential).getErrorCode());
                    assertEquals("ClientSecretNotFound", assertThrows(CredentialException.class,
                            () -> exchangeBuilder(method).clientSecretSupplier(() -> missing).build().exchange(subject())).getErrorCode());
                }
            }
        });
    }

    @Test
    void genericExchangeForwardsCurrentDelegationAndKeepsServerResult() {
        AtomicInteger calls = new AtomicInteger();
        withTransport(request -> {
            int call = calls.incrementAndGet();
            assertEquals(Collections.singletonList("delegation:issue"), request.getFormBody().get("scope"));
            assertEquals(Collections.singletonList("target"), request.getFormBody().get("audience"));
            assertEquals(Collections.singletonList("urn:example:delegation"), request.getFormBody().get("requested_token_type"));
            assertEquals(Collections.singletonList("signed"), request.getFormBody().get("client_assertion"));
            assertEquals(Collections.singletonList("federation"), request.getFormBody().get("application_federated_credential_name"));
            assertEquals(Collections.singletonList("custom-value"), request.getFormBody().get("custom_parameter"));
            assertEquals(Collections.singletonList(call == 1 ? "initial" : "delegation"), request.getFormBody().get("subject_token"));
            if (call == 1) {
                assertFalse(request.getFormBody().containsKey("actor_token"));
            } else {
                assertEquals(Collections.singletonList("agent"), request.getFormBody().get("actor_token"));
                assertEquals(Collections.singletonList("urn:example:actor"), request.getFormBody().get("actor_token_type"));
            }
            return call < 3 ? new HttpResponse(200, DELEGATION)
                    : new HttpResponse(400, "{\"error\":\"invalid_target\"}");
        }, () -> {
            IDaaSTokenExchangeCredentialProvider provider = exchangeBuilder(TokenAuthnMethod.OIDC).build();
            Map<String, String> fields = subject();
            fields.put("scope", "delegation:issue");
            fields.put("audience", "target");
            fields.put("requested_token_type", "urn:example:delegation");
            fields.put("client_assertion", "signed");
            fields.put("application_federated_credential_name", "federation");
            fields.put("custom_parameter", "custom-value");
            IDaaSCredential result = provider.exchange(Collections.unmodifiableMap(fields));
            assertEquals("narrower", result.getScope());
            assertEquals("N_A", result.getTokenType());
            assertEquals("urn:example:delegation", result.getIssuedTokenType());
            assertEquals(0, result.getExpiresIn());
            assertEquals(0, result.getExpiresAt());
            assertFalse(fields.containsKey("client_id"));
            fields.put("subject_token", result.getAccessToken());
            fields.put("subject_token_type", result.getIssuedTokenType());
            fields.put("actor_token", "agent");
            fields.put("actor_token_type", "urn:example:actor");
            assertEquals("delegation", provider.exchange(fields).getAccessToken());
            assertEquals("invalid_target", assertThrows(ClientException.class, () -> provider.exchange(fields)).getErrorCode());
        });
        assertEquals(3, calls.get());
    }

    @Test
    void agiDelegationsUseTheCurrentSubjectAndActorIncludingAfterDenial() {
        AtomicInteger calls = new AtomicInteger();
        withTransport(request -> {
            int call = calls.incrementAndGet();
            assertEquals(Collections.singletonList(call == 1 ? "initial" : "opaque"), request.getFormBody().get("subject_token"));
            assertEquals(Collections.singletonList("agent-" + call), request.getFormBody().get("actor_token"));
            assertEquals(Collections.singletonList(OAuth2Constants.AGI_ACTOR_TOKEN_TYPE), request.getFormBody().get("actor_token_type"));
            assertEquals(Collections.singletonList(SECRET), request.getFormBody().get("client_secret"));
            assertEquals(Collections.singletonList(CLIENT), request.getFormBody().get("client_id"));
            assertFalse(request.getHeaders().containsKey("Authorization"));
            return call == 3 ? new HttpResponse(400, "{\"error\":\"invalid_grant\"}") : new HttpResponse(200, ACCESS);
        }, () -> {
            IDaaSMachineTokenExchangeCredentialProvider provider = exchangeBuilder(TokenAuthnMethod.CLIENT_SECRET_POST)
                    .clientSecretSupplier(() -> SECRET).build();
            IDaaSCredential first = provider.getCredential("initial", OAuth2Constants.ACCESS_TOKEN_TYPE,
                    OAuth2Constants.ACCESS_TOKEN_TYPE, "read", "agent-1", OAuth2Constants.AGI_ACTOR_TOKEN_TYPE);
            Map<String, String> fields = subject();
            fields.put("subject_token", first.getAccessToken());
            fields.put("subject_token_type", first.getIssuedTokenType());
            fields.put("actor_token_type", OAuth2Constants.AGI_ACTOR_TOKEN_TYPE);
            fields.put("actor_token", "agent-2");
            IDaaSCredential nested = provider.exchange(fields);
            fields.put("subject_token", nested.getAccessToken());
            fields.put("actor_token", "agent-3");
            assertEquals("invalid_grant", assertThrows(ClientException.class, () -> provider.exchange(fields)).getErrorCode());
            fields.put("actor_token", "agent-4");
            assertEquals("opaque", provider.exchange(fields).getAccessToken());
        });
        assertEquals(4, calls.get());
    }

    @Test
    void rejectsIncompleteActorAndConflictingIdentityOrGrantBeforeSending() {
        IDaaSTokenExchangeCredentialProvider provider = exchangeBuilder(TokenAuthnMethod.CLIENT_SECRET_POST).build();
        for (String field : Arrays.asList("actor_token", "actor_token_type", "grant_type", "client_id", "client_assertion")) {
            Map<String, String> fields = subject();
            fields.put(field, "mismatch");
            assertThrows(IllegalArgumentException.class, () -> provider.exchange(fields));
        }
        assertThrows(IllegalArgumentException.class, () -> provider.exchange(Collections.emptyMap()));
    }

    @Test
    void rejectsConflictingAuthenticationFieldsBeforeReadingOrSendingSecrets() {
        withTransport(request -> { throw new AssertionError("Unexpected request"); }, () -> {
            for (TokenAuthnMethod method : Arrays.asList(TokenAuthnMethod.CLIENT_SECRET_BASIC, TokenAuthnMethod.CLIENT_SECRET_POST)) {
                IDaaSTokenExchangeCredentialProvider provider = exchangeBuilder(method)
                        .clientSecretSupplier(() -> { throw new AssertionError("Unexpected secret lookup"); }).build();
                for (String field : Arrays.asList("client_assertion", "client_assertion_type")) {
                    Map<String, String> fields = subject();
                    fields.put(field, "conflicting");
                    assertThrows(IllegalArgumentException.class, () -> provider.exchange(fields));
                }
            }
            for (TokenAuthnMethod method : Arrays.asList(TokenAuthnMethod.OIDC, TokenAuthnMethod.PCA, TokenAuthnMethod.PKCS7,
                    TokenAuthnMethod.CLIENT_SECRET_JWT, TokenAuthnMethod.PRIVATE_KEY_JWT)) {
                IDaaSTokenExchangeCredentialProvider provider = exchangeBuilder(method).build();
                Map<String, String> fields = subject();
                fields.put("client_assertion", "signed");
                fields.put("client_secret", SECRET);
                assertTrue(assertThrows(IllegalArgumentException.class, () -> provider.exchange(fields)).getMessage().contains("client_secret"));
                fields.remove("client_secret");
                fields.put("client_assertion_type", "conflicting");
                assertTrue(assertThrows(IllegalArgumentException.class, () -> provider.exchange(fields)).getMessage().contains("client_assertion_type"));
            }
        });
    }

    @Test
    void invalidWireTokensDoNotExposeResponseAndExchangeRequiresAnIssuedType() {
        String prefix = "{\"access_token\":\"private-marker\",\"token_type\":\"Bearer\",";
        for (String body : Arrays.asList("private-marker", "null", "{}", prefix + "\"expires_in\":0}",
                prefix + "\"expires_at\":" + (Instant.now().getEpochSecond() + 3600) + "}",
                prefix + "\"expires_in\":-1}", prefix + "\"expires_in\":1.5}", prefix + "\"expires_in\":\"30\"}",
                prefix + "\"expires_in\":999999999999999999999}", prefix + "\"expires_in\":20,\"expires_at\":1}",
                prefix + "\"expires_in\":60,\"expires_at\":0}", prefix + "\"expires_in\":60,\"expires_at\":\"1900000000\"}",
                prefix + "\"expires_in\":60,\"expires_at\":9223372036854775807}",
                "{\"access_token\":true,\"token_type\":\"Bearer\",\"expires_in\":30}",
                "{\"access_token\":\"opaque\",\"expires_in\":30}",
                "{\"access_token\":\" \",\"token_type\":\"Bearer\",\"expires_in\":30}",
                "{\"access_token\":\"private-marker\",\"token_type\":\"N_A\",\"expires_in\":30}")) {
            withTransport(request -> new HttpResponse(200, body), () -> {
                CredentialException error = assertThrows(CredentialException.class,
                        () -> OAuth2TokenUtil.getTokenWithClientSecretPost(CLIENT, SECRET, ENDPOINT, "read"));
                assertEquals("InvalidTokenResponse", error.getErrorCode());
                assertFalse(error.getMessage().contains("private-marker"));
            });
        }
        withTransport(request -> new HttpResponse(200, prefix + "\"expires_in\":60}"), () -> assertEquals(
                "InvalidTokenResponse", assertThrows(CredentialException.class, () -> exchangeBuilder(TokenAuthnMethod.CLIENT_SECRET_POST)
                        .clientSecretSupplier(() -> SECRET).build().exchange(subject())).getErrorCode()));
    }

    @Test
    void pluginTokensUseTheEarlierDeadlineAndRejectExpiredResults() {
        long earlierDeadline = Instant.now().getEpochSecond() + 30;
        IDaaSTokenResponse pluginToken = new IDaaSTokenResponse();
        pluginToken.setAccessToken("plugin-access");
        pluginToken.setExpiresIn(100);
        pluginToken.setExpiresAt(earlierDeadline);
        IDaaSMachineCredentialProvider plugin = IDaaSMachineCredentialProvider.builder().clientId(CLIENT)
                .scope("read").tokenEndpoint(ENDPOINT).authnMethod(TokenAuthnMethod.PLUGIN)
                .pluginTokenLookup((name, scope) -> pluginToken).build();
        IDaaSCredential accepted = plugin.getCredential();
        assertEquals(earlierDeadline, accepted.getExpiresAt());
        assertEquals("Bearer", accepted.getTokenType());
        assertNull(pluginToken.getTokenType());
        pluginToken.setExpiresAt(Instant.now().getEpochSecond() - 1);
        assertEquals("InvalidTokenResponse", assertThrows(CredentialException.class, plugin::refreshCredential).getErrorCode());
        pluginToken.setExpiresAt(earlierDeadline);
        pluginToken.setTokenType("N_A");
        assertEquals("InvalidTokenResponse", assertThrows(CredentialException.class, plugin::refreshCredential).getErrorCode());
    }

    @Test
    void relativeLifetimeStartsAtRequestStart() {
        Instant started = Instant.now().minusSeconds(10);
        IDaaSTokenResponse token = new IDaaSTokenResponse();
        token.setAccessToken("opaque");
        token.setTokenType("bearer");
        token.setExpiresIn(60);
        token.setExpiresAt(started.plusSeconds(100).getEpochSecond());
        assertEquals(started.plusSeconds(60).getEpochSecond(), IDaaSTokenResponse.validateAccessToken(token, started).getExpiresAt());
    }
}

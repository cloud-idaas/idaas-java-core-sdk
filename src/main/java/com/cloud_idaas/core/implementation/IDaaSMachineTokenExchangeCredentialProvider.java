package com.cloud_idaas.core.implementation;

import com.cloud_idaas.core.credential.IDaaSCredential;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.domain.constants.ClientAssertionType;
import com.cloud_idaas.core.http.OAuth2TokenUtil;
import com.cloud_idaas.core.http.OAuth2TokenClient;
import com.cloud_idaas.core.http.HttpClient;
import java.time.Clock;
import com.cloud_idaas.core.provider.IDaaSTokenExchangeCredentialProvider;
import com.cloud_idaas.core.provider.JwtClientAssertionProvider;
import com.cloud_idaas.core.provider.OidcTokenProvider;
import com.cloud_idaas.core.provider.Pkcs7AttestedDocumentProvider;
import com.cloud_idaas.core.util.StringUtil;
import com.cloud_idaas.core.util.TokenAuthnMethod;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.cloud_idaas.core.domain.constants.OAuth2Constants.*;

/**
 * Each exchange captures its authentication settings before processing the request.
 * Synchronize on this provider when updating multiple settings as a group.
 */
public class IDaaSMachineTokenExchangeCredentialProvider implements IDaaSTokenExchangeCredentialProvider {
    private static final List<String> FORM_FIELDS = Arrays.asList(CLIENT_ID, CLIENT_SECRET, CLIENT_ASSERTION, CLIENT_ASSERTION_TYPE,
            SUBJECT_TOKEN, SUBJECT_TOKEN_TYPE, REQUESTED_TOKEN_TYPE, ACTOR_TOKEN, ACTOR_TOKEN_TYPE, GRANT_TYPE, SCOPE, AUDIENCE,
            APPLICATION_FEDERATED_CREDENTIAL_NAME, CLIENT_X509_CERTIFICATE, X509_CERT_CHAINS, "resource");
    private TokenAuthnMethod authnMethod = TokenAuthnMethod.CLIENT_SECRET_POST;
    private final String clientId;
    private final String scope;
    private final String tokenEndpoint;

    private Supplier<String> clientSecretSupplier;
    /**
     * When using private_key_jwt、client_secret_jwt、pca Authentication method, this parameter is required.
     */
    private JwtClientAssertionProvider clientAssertionProvider;

    private String applicationFederatedCredentialName;
    /**
     * When using PKCS7 authentication method, this parameter is required.
     */
    private Pkcs7AttestedDocumentProvider attestedDocumentProvider;
    /**
     * When using OIDC authentication method, this parameter is required.
     */
    private OidcTokenProvider oidcTokenProvider;
    /**
     * When using PCA authentication method, this parameter is required.
     */
    private String clientX509Certificate;
    private String x509CertChains;

    private String pluginName;
    private final OAuth2TokenClient tokens;

    private IDaaSMachineTokenExchangeCredentialProvider(IDaaSTokenExchangeCredentialProviderBuilder builder) {
        this.tokens = new OAuth2TokenClient(builder.httpClient, builder.clock);
        if (StringUtil.isBlank(builder.clientId)) {
            throw new IllegalArgumentException("clientId is blank");
        }
        if (StringUtil.isBlank(builder.scope)) {
            throw new IllegalArgumentException("scope is blank");
        }
        if (StringUtil.isBlank(builder.tokenEndpoint)) {
            throw new IllegalArgumentException("tokenEndpoint is blank");
        }

        if (builder.authnMethod != null) {
            this.authnMethod = builder.authnMethod;
        }
        this.clientId = builder.clientId;
        this.scope = builder.scope;
        this.tokenEndpoint = builder.tokenEndpoint;
        this.clientSecretSupplier = builder.clientSecretSupplier;
        this.clientAssertionProvider = builder.clientAssertionProvider;
        this.applicationFederatedCredentialName = builder.applicationFederatedCredentialName;
        this.attestedDocumentProvider = builder.attestedDocumentProvider;
        this.oidcTokenProvider = builder.oidcTokenProvider;
        this.clientX509Certificate = builder.clientX509Certificate;
        this.x509CertChains = builder.x509CertChains;
        this.pluginName = builder.pluginName;
    }

    @Override
    public IDaaSCredential getCredential(String accessToken, String tokenType, String requestedTokenType) {
        return getTokenByTokenExchange(accessToken, tokenType, requestedTokenType, scope, null, null);
    }

    public IDaaSCredential getCredential(String accessToken, String tokenType, String requestedTokenType, String scope,
                                        String actorToken, String actorTokenType) {
        if (StringUtil.isBlank(actorToken) || StringUtil.isBlank(actorTokenType)) {
            throw new IllegalArgumentException("actor Token or actor Token Type is blank");
        }
        return getTokenByTokenExchange(accessToken, tokenType, requestedTokenType, scope, actorToken, actorTokenType);
    }

    public synchronized TokenAuthnMethod getAuthnMethod() {
        return authnMethod;
    }

    public synchronized void setAuthnMethod(TokenAuthnMethod authnMethod) {
        this.authnMethod = authnMethod;
    }

    public String getClientId() {
        return clientId;
    }

    public String getScope() {
        return scope;
    }

    public String getTokenEndpoint() {
        return tokenEndpoint;
    }

    public synchronized Supplier<String> getClientSecretSupplier() {
        return clientSecretSupplier;
    }

    public synchronized void setClientSecretSupplier(Supplier<String> clientSecretSupplier) {
        this.clientSecretSupplier = clientSecretSupplier;
    }

    public synchronized JwtClientAssertionProvider getClientAssertionProvider() {
        return clientAssertionProvider;
    }

    public synchronized void setClientAssertionProvider(JwtClientAssertionProvider clientAssertionProvider) {
        this.clientAssertionProvider = clientAssertionProvider;
    }

    public synchronized String getApplicationFederatedCredentialName() {
        return applicationFederatedCredentialName;
    }

    public synchronized void setApplicationFederatedCredentialName(String applicationFederatedCredentialName) {
        this.applicationFederatedCredentialName = applicationFederatedCredentialName;
    }

    public synchronized Pkcs7AttestedDocumentProvider getAttestedDocumentProvider() {
        return attestedDocumentProvider;
    }

    public synchronized void setAttestedDocumentProvider(Pkcs7AttestedDocumentProvider attestedDocumentProvider) {
        this.attestedDocumentProvider = attestedDocumentProvider;
    }

    public synchronized OidcTokenProvider getOidcTokenProvider() {
        return oidcTokenProvider;
    }

    public synchronized void setOidcTokenProvider(OidcTokenProvider oidcTokenProvider) {
        this.oidcTokenProvider = oidcTokenProvider;
    }

    public synchronized String getClientX509Certificate() {
        return clientX509Certificate;
    }

    public synchronized void setClientX509Certificate(String clientX509Certificate) {
        this.clientX509Certificate = clientX509Certificate;
    }

    public synchronized String getX509CertChains() {
        return x509CertChains;
    }

    public synchronized void setX509CertChains(String x509CertChains) {
        this.x509CertChains = x509CertChains;
    }

    public synchronized String getPluginName() {
        return pluginName;
    }

    public synchronized void setPluginName(String pluginName) {
        this.pluginName = pluginName;
    }

    private IDaaSTokenResponse getTokenByTokenExchange(String subjectToken, String subjectType, String requestedType,
                                                       String requestedScope, String actor, String actorType) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put(SUBJECT_TOKEN, subjectToken);
        parameters.put(SUBJECT_TOKEN_TYPE, subjectType);
        putOptional(parameters, REQUESTED_TOKEN_TYPE, requestedType);
        putOptional(parameters, SCOPE, requestedScope);
        putOptional(parameters, ACTOR_TOKEN, actor);
        putOptional(parameters, ACTOR_TOKEN_TYPE, actorType);
        return exchange(parameters);
    }

    private static void putOptional(Map<String, String> parameters, String key, String value) {
        if (value != null) {
            parameters.put(key, value);
        }
    }

    /**
     * Exchanges the current subject and optional actor using OAuth form field names.
     * Explicit assertion material and extension fields are passed through. Client identity
     * and authentication method come from this provider. No exchange result is cached.
     */
    @Override
    public IDaaSTokenResponse exchange(Map<String, String> parameters) {
        if (parameters == null) throw new IllegalArgumentException("Exchange parameters must be provided");
        AuthenticationSnapshot auth = authenticationSnapshot();
        Map<String, String> fields = new LinkedHashMap<>(parameters);
        boolean secretAuth = auth.authnMethod == TokenAuthnMethod.CLIENT_SECRET_BASIC || auth.authnMethod == TokenAuthnMethod.CLIENT_SECRET_POST;
        if (fields.containsKey(CLIENT_SECRET)) {
            if (!secretAuth) {
                throw new IllegalArgumentException("client_secret is incompatible with the configured authentication method");
            }
            required(fields.get(CLIENT_SECRET), CLIENT_SECRET);
        }
        if (secretAuth && (fields.containsKey(CLIENT_ASSERTION) || fields.containsKey(CLIENT_ASSERTION_TYPE))) {
            throw new IllegalArgumentException("client_assertion is incompatible with secret authentication");
        }
        fields.forEach((name, value) -> {
            if (StringUtil.isBlank(name)) {
                throw new IllegalArgumentException("Exchange parameter name must not be blank");
            }
            if (StringUtil.isBlank(value)) {
                // Extension names are caller-controlled and may contain sensitive data.
                throw new IllegalArgumentException(FORM_FIELDS.contains(name)
                        ? "Missing token exchange field: " + name : "Missing value for token exchange extension");
            }
        });
        if (!fields.containsKey(SUBJECT_TOKEN) || !fields.containsKey(SUBJECT_TOKEN_TYPE)) {
            throw new IllegalArgumentException("subject_token and subject_token_type are required");
        }
        if (fields.containsKey(ACTOR_TOKEN) != fields.containsKey(ACTOR_TOKEN_TYPE)) {
            throw new IllegalArgumentException("actor_token and actor_token_type must be supplied together");
        }
        if (fields.containsKey(GRANT_TYPE) && !TOKEN_EXCHANGE_GRANT_TYPE_VALUE.equals(fields.get(GRANT_TYPE))) {
            throw new IllegalArgumentException("Expected token exchange grant_type");
        }
        if (fields.containsKey(CLIENT_ID) && !clientId.equals(fields.get(CLIENT_ID))) {
            throw new IllegalArgumentException("client_id differs from configured identity");
        }
        fields.put(GRANT_TYPE, TOKEN_EXCHANGE_GRANT_TYPE_VALUE);
        fields.putIfAbsent(SCOPE, scope);
        if (auth.authnMethod == TokenAuthnMethod.CLIENT_SECRET_BASIC) {
            fields.remove(CLIENT_ID);
            String secret = fields.remove(CLIENT_SECRET);
            return tokens.postBasicTokenEndpoint(asForm(fields), tokenEndpoint, clientId,
                    secret == null ? auth.clientSecret() : secret);
        }
        fields.put(CLIENT_ID, clientId);
        auth.addAuthentication(fields);
        return tokens.postTokenEndpoint(asForm(fields), tokenEndpoint);
    }

    private synchronized AuthenticationSnapshot authenticationSnapshot() {
        return new AuthenticationSnapshot(this);
    }

    private static final class AuthenticationSnapshot {
        private final TokenAuthnMethod authnMethod;
        private final Supplier<String> clientSecretSupplier;
        private final JwtClientAssertionProvider clientAssertionProvider;
        private final Pkcs7AttestedDocumentProvider attestedDocumentProvider;
        private final OidcTokenProvider oidcTokenProvider;
        private final String applicationFederatedCredentialName;
        private final String clientX509Certificate;
        private final String x509CertChains;

        private AuthenticationSnapshot(IDaaSMachineTokenExchangeCredentialProvider provider) {
            this.authnMethod = provider.authnMethod;
            this.clientSecretSupplier = provider.clientSecretSupplier;
            this.clientAssertionProvider = provider.clientAssertionProvider;
            this.attestedDocumentProvider = provider.attestedDocumentProvider;
            this.oidcTokenProvider = provider.oidcTokenProvider;
            this.applicationFederatedCredentialName = provider.applicationFederatedCredentialName;
            this.clientX509Certificate = provider.clientX509Certificate;
            this.x509CertChains = provider.x509CertChains;
        }

        private void addAuthentication(Map<String, String> fields) {
            switch (authnMethod) {
                case CLIENT_SECRET_POST:
                    fields.computeIfAbsent(CLIENT_SECRET, key -> clientSecret());
                    return;
                case PRIVATE_KEY_JWT:
                case CLIENT_SECRET_JWT:
                    addAssertion(fields, ClientAssertionType.OAUTH_JWT_BEARER,
                            () -> clientAssertionProvider == null ? null : clientAssertionProvider.getClientAssertion());
                    return;
                case PKCS7:
                    addAssertion(fields, ClientAssertionType.PKCS7_BEARER,
                            () -> attestedDocumentProvider == null ? null : attestedDocumentProvider.getAttestedDocument());
                    break;
                case OIDC:
                    addAssertion(fields, ClientAssertionType.OIDC_BEARER,
                            () -> oidcTokenProvider == null ? null : oidcTokenProvider.getOidcToken());
                    break;
                case PCA:
                    addAssertion(fields, ClientAssertionType.PRIVATE_CA_JWT_BEARER,
                            () -> clientAssertionProvider == null ? null : clientAssertionProvider.getClientAssertion());
                    fields.computeIfAbsent(CLIENT_X509_CERTIFICATE, key -> required(clientX509Certificate, key));
                    fields.computeIfAbsent(X509_CERT_CHAINS, key -> required(x509CertChains, key));
                    break;
                default:
                    throw new UnsupportedOperationException("Unsupported token exchange authentication method");
            }
            // Only the federated PKCS7, OIDC and PCA branches reach this point.
            fields.computeIfAbsent(APPLICATION_FEDERATED_CREDENTIAL_NAME, key -> required(applicationFederatedCredentialName, key));
        }

        private String clientSecret() {
            String secret = clientSecretSupplier == null ? System.getenv("ALIBABA_CLOUD_EIAM_APP_CLIENT_SECRET") : clientSecretSupplier.get();
            return OAuth2TokenUtil.requireClientSecret(secret);
        }
    }

    private static void addAssertion(Map<String, String> fields, String type, Supplier<String> assertion) {
        String suppliedType = fields.putIfAbsent(CLIENT_ASSERTION_TYPE, type);
        if (suppliedType != null && !type.equals(suppliedType)) {
            throw new IllegalArgumentException("client_assertion_type differs from the configured authentication method");
        }
        fields.computeIfAbsent(CLIENT_ASSERTION, key -> required(assertion.get(), key));
    }

    private static String required(String value, String field) {
        if (StringUtil.isBlank(value)) {
            throw new IllegalArgumentException("Missing token exchange field: " + field);
        }
        return value;
    }

    private static Map<String, List<String>> asForm(Map<String, String> fields) {
        Map<String, List<String>> form = new LinkedHashMap<>();
        fields.forEach((key, value) -> form.put(key, Collections.singletonList(value)));
        return form;
    }

    public static IDaaSTokenExchangeCredentialProviderBuilder builder() {return new IDaaSTokenExchangeCredentialProviderBuilder();}

    public static final class IDaaSTokenExchangeCredentialProviderBuilder{
        private String x509CertChains;
        private String clientX509Certificate;
        private OidcTokenProvider oidcTokenProvider;
        private Pkcs7AttestedDocumentProvider attestedDocumentProvider;
        private String applicationFederatedCredentialName;
        private JwtClientAssertionProvider clientAssertionProvider;
        private Supplier<String> clientSecretSupplier;
        private String tokenEndpoint;
        private String scope;
        private String clientId;
        private TokenAuthnMethod authnMethod;
        private String pluginName;

        private HttpClient httpClient;
        private Clock clock = Clock.systemUTC();

        public IDaaSTokenExchangeCredentialProviderBuilder httpClient(HttpClient value) {
            if (value == null) throw new IllegalArgumentException("httpClient cannot be null");
            this.httpClient = value;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder clock(Clock value) {
            if (value == null) throw new IllegalArgumentException("clock cannot be null");
            this.clock = value;
            return this;
        }

        private IDaaSTokenExchangeCredentialProviderBuilder() {
        }

        public static IDaaSTokenExchangeCredentialProviderBuilder anIDaaSTokenExchangeCredentialProviderBuilder() {
            return new IDaaSTokenExchangeCredentialProviderBuilder();
        }

        public IDaaSTokenExchangeCredentialProviderBuilder x509CertChains(String x509CertChains) {
            this.x509CertChains = x509CertChains;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder clientX509Certificate(String clientX509Certificate) {
            this.clientX509Certificate = clientX509Certificate;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder oidcTokenProvider(OidcTokenProvider oidcTokenProvider) {
            this.oidcTokenProvider = oidcTokenProvider;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder attestedDocumentProvider(Pkcs7AttestedDocumentProvider attestedDocumentProvider) {
            this.attestedDocumentProvider = attestedDocumentProvider;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder applicationFederatedCredentialName(String applicationFederatedCredentialName) {
            this.applicationFederatedCredentialName = applicationFederatedCredentialName;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder clientAssertionProvider(JwtClientAssertionProvider clientAssertionProvider) {
            this.clientAssertionProvider = clientAssertionProvider;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder clientSecretSupplier(Supplier<String> clientSecretSupplier) {
            this.clientSecretSupplier = clientSecretSupplier;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder tokenEndpoint(String tokenEndpoint) {
            this.tokenEndpoint = tokenEndpoint;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder scope(String scope) {
            this.scope = scope;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder authnMethod(TokenAuthnMethod authnMethod) {
            this.authnMethod = authnMethod;
            return this;
        }

        public IDaaSTokenExchangeCredentialProviderBuilder pluginName(String pluginName) {
            this.pluginName = pluginName;
            return this;
        }

        public IDaaSMachineTokenExchangeCredentialProvider build() {
            return new IDaaSMachineTokenExchangeCredentialProvider(this);
        }
    }
}

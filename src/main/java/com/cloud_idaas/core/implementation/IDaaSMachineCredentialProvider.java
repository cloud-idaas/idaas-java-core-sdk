package com.cloud_idaas.core.implementation;

import com.cloud_idaas.core.cache.RefreshResult;
import com.cloud_idaas.core.credential.IDaaSCredential;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.http.HttpClient;
import com.cloud_idaas.core.http.OAuth2TokenClient;
import java.time.Clock;
import com.cloud_idaas.core.provider.IDaaSCredentialProvider;
import com.cloud_idaas.core.provider.JwtClientAssertionProvider;
import com.cloud_idaas.core.provider.OidcTokenProvider;
import com.cloud_idaas.core.provider.Pkcs7AttestedDocumentProvider;
import com.cloud_idaas.core.util.StringUtil;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.function.Supplier;
import java.util.function.BiFunction;

/** Configure authentication before sharing a provider. To change several settings together,
 * synchronize on the provider while calling its setters. An ongoing refresh keeps its captured settings. */
public class IDaaSMachineCredentialProvider extends AbstractRefreshedCredentialProvider<IDaaSCredential> implements IDaaSCredentialProvider {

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
    private final BiFunction<String, String, IDaaSTokenResponse> pluginTokenLookup;

    private static final Logger LOGGER = LoggerFactory.getLogger(IDaaSMachineCredentialProvider.class);

    private IDaaSMachineCredentialProvider(IDaaSMachineCredentialProviderBuilder builder) {
        super(builder);
        this.tokens = new OAuth2TokenClient(builder.httpClient, clock);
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
        this.pluginTokenLookup = builder.pluginTokenLookup;
    }

    @Override
    public IDaaSCredential getCredential() {
        return this.getCachedResultSupplier().get();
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

    private static String clientSecret(Supplier<String> clientSecretSupplier) {
        return clientSecretSupplier == null ? System.getenv("ALIBABA_CLOUD_EIAM_APP_CLIENT_SECRET") : clientSecretSupplier.get();
    }

    private IDaaSTokenResponse getTokenFromIDaaS() {
        final TokenAuthnMethod authnMethod;
        final Supplier<String> clientSecretSupplier;
        final JwtClientAssertionProvider clientAssertionProvider;
        final String applicationFederatedCredentialName;
        final Pkcs7AttestedDocumentProvider attestedDocumentProvider;
        final OidcTokenProvider oidcTokenProvider;
        final String clientX509Certificate;
        final String x509CertChains;
        final String pluginName;
        // Capture one configuration without holding the provider lock across plugin, supplier or network calls.
        synchronized (this) {
            authnMethod = this.authnMethod;
            clientSecretSupplier = this.clientSecretSupplier;
            clientAssertionProvider = this.clientAssertionProvider;
            applicationFederatedCredentialName = this.applicationFederatedCredentialName;
            attestedDocumentProvider = this.attestedDocumentProvider;
            oidcTokenProvider = this.oidcTokenProvider;
            clientX509Certificate = this.clientX509Certificate;
            x509CertChains = this.x509CertChains;
            pluginName = this.pluginName;
        }
        switch (authnMethod) {
            case CLIENT_SECRET_BASIC:
                return tokens.getTokenWithClientSecretBasic(clientId, clientSecret(clientSecretSupplier), tokenEndpoint, scope);
            case CLIENT_SECRET_POST:
                return tokens.getTokenWithClientSecretPost(clientId, clientSecret(clientSecretSupplier), tokenEndpoint, scope);
            case CLIENT_SECRET_JWT:
            case PRIVATE_KEY_JWT:
                if (clientAssertionProvider == null) {
                    throw new IllegalArgumentException("clientAssertionProvider is null.");
                }
                return tokens.getTokenWithClientAssertion(clientId, clientAssertionProvider.getClientAssertion(), tokenEndpoint, scope);
            case PKCS7:
                if (StringUtil.isBlank(applicationFederatedCredentialName)) {
                    throw new IllegalArgumentException("applicationFederatedCredentialName is blank");
                }
                if (attestedDocumentProvider == null) {
                    throw new IllegalArgumentException("attestedDocumentProvider is null");
                }
                String pkcs7AttestedDocument = attestedDocumentProvider.getAttestedDocument();
                return tokens.getTokenWithPKCS7AttestedDocument(clientId, applicationFederatedCredentialName, pkcs7AttestedDocument, tokenEndpoint,
                        scope);
            case OIDC:
                if (StringUtil.isBlank(applicationFederatedCredentialName)) {
                    throw new IllegalArgumentException("applicationFederatedCredentialName is blank");
                }
                if (oidcTokenProvider == null) {
                    throw new IllegalArgumentException("oidcTokenProvider is null");
                }
                String oidcToken = oidcTokenProvider.getOidcToken();
                return tokens.getTokenWithOIDCFederatedCredential(clientId, applicationFederatedCredentialName, oidcToken, tokenEndpoint, scope);
            case PCA:
                if (clientAssertionProvider == null) {
                    throw new IllegalArgumentException("clientAssertionProvider is null.");
                }
                if (StringUtil.isBlank(applicationFederatedCredentialName)) {
                    throw new IllegalArgumentException("applicationFederatedCredentialName is blank");
                }
                if (StringUtil.isBlank(clientX509Certificate)) {
                    throw new IllegalArgumentException("clientX509Certificate is blank");
                }
                if (StringUtil.isBlank(x509CertChains)) {
                    throw new IllegalArgumentException("x509CertChains is blank");
                }
                return tokens.getTokenWithPCA(clientId, applicationFederatedCredentialName, clientX509Certificate, x509CertChains,
                        clientAssertionProvider.getClientAssertion(), tokenEndpoint, scope);
            case PLUGIN:
                if (pluginTokenLookup == null) {
                    return tokens.getTokenWithPlugin(pluginName, scope);
                }
                Instant started = clock.instant();
                return IDaaSTokenResponse.validatePluginAccessToken(pluginTokenLookup.apply(pluginName, scope), started, clock);
        }
        throw new UnsupportedOperationException("authn method is unsupported.");
    }

    public static IDaaSMachineCredentialProviderBuilder builder() {return new IDaaSMachineCredentialProviderBuilder();}

    @Override
    public RefreshResult<IDaaSCredential> refreshCredential() {
        IDaaSTokenResponse tokenResponse = getTokenFromIDaaS();
        Instant now = clock.instant();
        LOGGER.info("Machine Credential refresh, time: {}", now);
        if (tokenResponse.getExpiresAt() <= now.getEpochSecond()) {
            throw new com.cloud_idaas.core.exception.CredentialException("InvalidTokenResponse", "Access token expired before refresh completed");
        }
        return RefreshResult.forValidatedAccessToken(tokenResponse, now);
    }

    public static final class IDaaSMachineCredentialProviderBuilder
            extends AbstractRefreshedCredentialProvider.BuilderImpl<IDaaSMachineCredentialProvider, IDaaSMachineCredentialProviderBuilder> {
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
        private BiFunction<String, String, IDaaSTokenResponse> pluginTokenLookup;

        /** Sets the plugin lookup for this provider. Arguments are plugin name and requested scope. */
        public IDaaSMachineCredentialProviderBuilder pluginTokenLookup(BiFunction<String, String, IDaaSTokenResponse> lookup) {
            this.pluginTokenLookup = java.util.Objects.requireNonNull(lookup, "lookup");
            return this;
        }

        private HttpClient httpClient;

        public IDaaSMachineCredentialProviderBuilder httpClient(HttpClient value) {
            if (value == null) throw new IllegalArgumentException("httpClient cannot be null");
            this.httpClient = value;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder clock(Clock value) {
            return withClock(value);
        }

        private IDaaSMachineCredentialProviderBuilder() {
            asyncCredentialUpdateEnabled(true);
            staleValueBehavior(com.cloud_idaas.core.cache.StaleValueBehavior.LENIENT);
        }

        public static IDaaSMachineCredentialProviderBuilder anIDaaSMachineCredentialProvider() {return new IDaaSMachineCredentialProviderBuilder();}

        public IDaaSMachineCredentialProviderBuilder x509CertChains(String x509CertChains) {
            this.x509CertChains = x509CertChains;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder clientX509Certificate(String clientX509Certificate) {
            this.clientX509Certificate = clientX509Certificate;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder oidcTokenProvider(OidcTokenProvider oidcTokenProvider) {
            this.oidcTokenProvider = oidcTokenProvider;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder attestedDocumentProvider(Pkcs7AttestedDocumentProvider attestedDocumentProvider) {
            this.attestedDocumentProvider = attestedDocumentProvider;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder applicationFederatedCredentialName(String applicationFederatedCredentialName) {
            this.applicationFederatedCredentialName = applicationFederatedCredentialName;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder clientAssertionProvider(JwtClientAssertionProvider clientAssertionProvider) {
            this.clientAssertionProvider = clientAssertionProvider;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder clientSecretSupplier(Supplier<String> clientSecretSupplier) {
            this.clientSecretSupplier = clientSecretSupplier;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder tokenEndpoint(String tokenEndpoint) {
            this.tokenEndpoint = tokenEndpoint;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder scope(String scope) {
            this.scope = scope;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder authnMethod(TokenAuthnMethod authnMethod) {
            this.authnMethod = authnMethod;
            return this;
        }

        public IDaaSMachineCredentialProviderBuilder pluginName(String pluginName) {
            this.pluginName = pluginName;
            return this;
        }

        public IDaaSMachineCredentialProvider build() {
            return new IDaaSMachineCredentialProvider(this);
        }
    }
}

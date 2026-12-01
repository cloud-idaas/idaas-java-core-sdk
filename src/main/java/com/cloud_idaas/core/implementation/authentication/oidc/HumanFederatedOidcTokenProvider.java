package com.cloud_idaas.core.implementation.authentication.oidc;

import com.cloud_idaas.core.cache.RefreshResult;
import com.cloud_idaas.core.cache.StaleValueBehavior;
import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.domain.DeviceCodeResponse;
import com.cloud_idaas.core.domain.constants.ConfigPathConstants;
import com.cloud_idaas.core.domain.constants.ErrorCode;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.http.OAuth2TokenClient;
import com.cloud_idaas.core.implementation.AbstractRefreshedCredentialProvider;
import com.cloud_idaas.core.provider.OidcTokenProvider;
import com.cloud_idaas.core.util.*;
import org.apache.commons.lang3.exception.UncheckedInterruptedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

public class HumanFederatedOidcTokenProvider extends AbstractRefreshedCredentialProvider<IDaaSTokenResponse> implements OidcTokenProvider {

    private final TokenAuthnMethod authnMethod = TokenAuthnMethod.NONE;
    private final String clientId;
    private final String scope = "openid offline_access";
    private final String tokenEndpoint;
    private final String deviceAuthorizationEndpoint;
    private final OAuth2TokenClient tokens;
    private transient RefreshResult<IDaaSTokenResponse> refreshResult;
    private final AtomicBoolean firstStartup = new AtomicBoolean(true);
    private final String localHumanCachePath;

    private static final Logger LOGGER = LoggerFactory.getLogger(HumanFederatedOidcTokenProvider.class);

    private HumanFederatedOidcTokenProvider(IDaaSHumanOIDCTokenProviderBuilder builder) {
        super(builder);
        if (StringUtil.isBlank(builder.clientId)) {
            throw new IllegalArgumentException("clientId is blank");
        }
        if (StringUtil.isBlank(builder.tokenEndpoint)) {
            throw new IllegalArgumentException("tokenEndpoint is blank");
        }

        this.clientId = builder.clientId;
        this.tokenEndpoint = builder.tokenEndpoint;
        this.deviceAuthorizationEndpoint = builder.deviceAuthorizationEndpoint;
        this.tokens = new OAuth2TokenClient(null, clock);

        String envPath = System.getenv(ConfigPathConstants.ENV_HUMAN_CREDENTIAL_CACHE_PATH_KEY);
        if (StringUtil.isNoneBlank(envPath)) {
            this.localHumanCachePath = envPath;
        } else {
            this.localHumanCachePath = String.format(ConfigPathConstants.DEFAULT_HUMAN_CREDENTIAL_CACHE_PATH_TEMPLATE,
                    IDaaSCredentialProviderFactory.getIDaasInstanceId(), this.clientId);
        }

        // To prevent concurrent operation, get credential when constructor
        this.cachedResultSupplier.get();
    }

    public TokenAuthnMethod getAuthnMethod() {
        return authnMethod;
    }

    public String getClientId() {
        return clientId;
    }

    public String getTokenEndpoint() {
        return tokenEndpoint;
    }

    public String getDeviceAuthorizationEndpoint() {
        return deviceAuthorizationEndpoint;
    }

    public static IDaaSHumanOIDCTokenProviderBuilder builder() {
        return HumanFederatedOidcTokenProvider.IDaaSHumanOIDCTokenProviderBuilder.anIDaaSHumanOIDCTokenProvider();
    }

    @Override
    public RefreshResult<IDaaSTokenResponse> refreshCredential() {
        if (firstStartup.get()) {
            RefreshResult<IDaaSTokenResponse> localCacheResult = tryReuseLocalCache();
            if (localCacheResult != null) {
                this.refreshResult = localCacheResult;
                this.firstStartup.compareAndSet(true, false);
                return localCacheResult;
            }
            // Get token use device authorization
            IDaaSTokenResponse tokenResponse = getTokenWithDeviceAuthorization();
            this.firstStartup.compareAndSet(true, false);
            LOGGER.info("token authn time: {}", clock.millis());
            FileUtil.writeFile(this.localHumanCachePath, JSONUtil.toJSONString(tokenResponse));
            refreshResult = RefreshResult.forValidatedAccessToken(tokenResponse, clock.instant());
            return refreshResult;
        } else {
            // refresh token must saved by itself and the cache result supplier cannot be used,
            // it will lead to repeat calls and stack overflow.
            final String refreshToken = refreshResult.getValue().getRefreshToken();
            IDaaSTokenResponse tokenResponse = refreshToken(refreshToken);
            preserveRefreshToken(tokenResponse, refreshToken);
            LOGGER.info("token refresh time: {}", clock.millis());
            // Every time refresh token, write to local cache
            FileUtil.writeFile(this.localHumanCachePath, JSONUtil.toJSONString(tokenResponse));
            refreshResult = RefreshResult.forValidatedAccessToken(tokenResponse, clock.instant());
            return refreshResult;
        }
    }

    private RefreshResult<IDaaSTokenResponse> tryReuseLocalCache() {
        // Application run first, try to use local cache, to avoid repeated human authentication
        try {
            String localFileCachedResult = FileUtil.readFile(this.localHumanCachePath);
            IDaaSTokenResponse localToken = JSONUtil.parseObject(localFileCachedResult, IDaaSTokenResponse.class);
            if (localToken != null) {
                ValidatorUtil.validateLocalToken(localToken);
                Instant now = clock.instant();
                if (localToken.getExpiresAt() <= now.getEpochSecond() || localToken.willSoonExpire(now)) {
                    final String refreshToken = localToken.getRefreshToken();
                    IDaaSTokenResponse tokenResponse = refreshToken(refreshToken);
                    preserveRefreshToken(tokenResponse, refreshToken);
                    LOGGER.info("token refresh time: {}", clock.millis());
                    FileUtil.writeFile(this.localHumanCachePath, JSONUtil.toJSONString(tokenResponse));
                    refreshResult = RefreshResult.forValidatedAccessToken(tokenResponse, clock.instant());
                    return refreshResult;
                } else {
                    // Keep the persisted absolute expiry across restarts.
                    return RefreshResult.forValidatedAccessToken(IDaaSTokenResponse.validatePersistedAccessToken(localToken, clock), now);
                }
            }
        } catch (Exception e) {
            LOGGER.error("Read local cache failed: {}", e.getMessage());
        }
        return null;
    }

    @Override
    public String getOidcToken() {
        return cachedResultSupplier.get().getAccessToken();
    }

    private IDaaSTokenResponse refreshToken(String refreshToken) {
        if (StringUtil.isEmpty(refreshToken)) {
            throw new CredentialException(ErrorCode.REFRESH_TOKEN_EMPTY.getCode(), "refresh token is empty");
        }
        return tokens.refreshToken(clientId, refreshToken, tokenEndpoint);
    }

    private static void preserveRefreshToken(IDaaSTokenResponse response, String previousRefreshToken) {
        if (response == null) {
            throw new CredentialException("EmptyRefreshTokenResponse", "Token endpoint returned an empty refresh response");
        }
        if (StringUtil.isBlank(response.getRefreshToken())) response.setRefreshToken(previousRefreshToken);
    }

    private IDaaSTokenResponse getTokenWithDeviceAuthorization() {
        try {
            return tokens.authorizeDevice(clientId, scope, deviceAuthorizationEndpoint,
                    tokenEndpoint, this::displayDevicePrompt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UncheckedInterruptedException(e);
        }
    }

    private void displayDevicePrompt(DeviceCodeResponse deviceCodeResponse) {
        String verificationUrl = deviceCodeResponse.getVerificationUriComplete();
        if (verificationUrl == null) {
            verificationUrl = deviceCodeResponse.getVerificationUri();
            LOGGER.info("Enter the displayed user code {} at {}", deviceCodeResponse.getUserCode(), verificationUrl);
        } else {
            LOGGER.info("Open the verification URL in your browser: {}", verificationUrl);
        }
        try {
            BrowserUtil.open(new URI(verificationUrl));
        } catch (IOException | URISyntaxException | UnsupportedOperationException | SecurityException e) {
            LOGGER.warn("Open the verification URL manually: {}", verificationUrl);
        }
    }

    public static final class IDaaSHumanOIDCTokenProviderBuilder
            extends AbstractRefreshedCredentialProvider.BuilderImpl<HumanFederatedOidcTokenProvider, IDaaSHumanOIDCTokenProviderBuilder> {
        private String clientId;
        private String tokenEndpoint;
        private String deviceAuthorizationEndpoint;

        private IDaaSHumanOIDCTokenProviderBuilder() {
            asyncCredentialUpdateEnabled(true);
            staleValueBehavior(StaleValueBehavior.LENIENT);
        }

        private static IDaaSHumanOIDCTokenProviderBuilder anIDaaSHumanOIDCTokenProvider() {return new IDaaSHumanOIDCTokenProviderBuilder();}

        public IDaaSHumanOIDCTokenProviderBuilder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public IDaaSHumanOIDCTokenProviderBuilder tokenEndpoint(String tokenEndpoint) {
            this.tokenEndpoint = tokenEndpoint;
            return this;
        }

        public IDaaSHumanOIDCTokenProviderBuilder deviceAuthorizationEndpoint(String deviceAuthorizationEndpoint) {
            this.deviceAuthorizationEndpoint = deviceAuthorizationEndpoint;
            return this;
        }

        public IDaaSHumanOIDCTokenProviderBuilder clock(Clock value) {
            return withClock(value);
        }

        public HumanFederatedOidcTokenProvider build() {
            return new HumanFederatedOidcTokenProvider(this);
        }
    }
}

package com.cloud_idaas.core.credential;

import com.cloud_idaas.core.domain.constants.HttpConstants;
import com.cloud_idaas.core.domain.constants.OAuth2Constants;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.util.StringUtil;
import com.google.gson.annotations.SerializedName;

import java.io.Serializable;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.Clock;

public class IDaaSTokenResponse implements IDaaSCredential, Serializable {
    private static final long serialVersionUID = -8367812108696951221L;

    /**
     * Person authentication, write the related refresh token to local storage for refreshing to avoid multiple logins
     */
    @SerializedName("access_token")
    private String accessToken;

    /**
     * Going forward, this id token will not be used, use access token instead
     */
    @SerializedName("id_token")
    private String idToken;
    /**
     * Person authentication, write the related refresh token to local storage for refreshing to avoid multiple logins
     */
    @SerializedName("refresh_token")
    private String refreshToken;

    @SerializedName("token_type")
    private String tokenType;

    @SerializedName("issued_token_type")
    private String issuedTokenType;

    /**
     * Token expiration time in seconds
     */
    @SerializedName("expires_in")
    private long expiresIn;
    /**
     * Token expiration time as Unix timestamp in seconds
     */
    @SerializedName("expires_at")
    private long expiresAt;

    @SerializedName("scope")
    private String scope;

    @Override
    public String getScope() { return scope; }

    public void setScope(String scope) { this.scope = scope; }

    /** Validates and normalizes the supplied access token in place, capping expiry at the earliest known deadline. */
    public static IDaaSTokenResponse validateAccessToken(IDaaSTokenResponse response, Instant requestStartedAt) {
        return validateAccessToken(response, requestStartedAt, Clock.systemUTC());
    }

    /** Validates and normalizes the supplied response in place using the given clock. */
    public static IDaaSTokenResponse validateAccessToken(IDaaSTokenResponse response, Instant requestStartedAt, Clock clock) {
        return validate(response, requestStartedAt, TokenContract.HTTP_ACCESS, clock);
    }

    /** The original plugin SPI supplies an access token and may omit its implicit Bearer type. */
    public static IDaaSTokenResponse validatePluginAccessToken(IDaaSTokenResponse response, Instant requestStartedAt) {
        return validatePluginAccessToken(response, requestStartedAt, Clock.systemUTC());
    }

    public static IDaaSTokenResponse validatePluginAccessToken(IDaaSTokenResponse response, Instant requestStartedAt, Clock clock) {
        if (response == null) {
            throw invalid("Missing plugin access token");
        }
        // Providers may reuse their response instance. Normalize only an SDK-owned snapshot.
        IDaaSTokenResponse copy = new IDaaSTokenResponse();
        copy.accessToken = response.getAccessToken();
        copy.tokenType = response.getTokenType();
        if (StringUtil.isBlank(copy.tokenType)) {
            copy.tokenType = HttpConstants.BEARER;
        }
        copy.issuedTokenType = response.getIssuedTokenType();
        copy.expiresIn = response.getExpiresIn();
        copy.expiresAt = response.getExpiresAt();
        copy.scope = response.getScope();
        copy.idToken = response.getIdToken();
        copy.refreshToken = response.getRefreshToken();
        return validate(copy, requestStartedAt, TokenContract.LEGACY_ACCESS, clock);
    }

    /** Validates and normalizes an RFC 8693 result in place. Non-access token types may omit their lifetime. */
    public static IDaaSTokenResponse validateExchange(IDaaSTokenResponse response, Instant requestStartedAt) {
        return validateExchange(response, requestStartedAt, Clock.systemUTC());
    }

    /** Validates and normalizes the supplied exchange result in place using the given clock. */
    public static IDaaSTokenResponse validateExchange(IDaaSTokenResponse response, Instant requestStartedAt, Clock clock) {
        return validate(response, requestStartedAt, TokenContract.EXCHANGE, clock);
    }

    /** Restores and normalizes a persisted access token in place. The stored absolute deadline is authoritative. */
    public static IDaaSTokenResponse validatePersistedAccessToken(IDaaSTokenResponse token, Clock clock) {
        if (token == null || token.expiresAt <= 0) throw invalid("Missing persisted token expiry");
        return validate(token, clock.instant(), TokenContract.LEGACY_ACCESS, clock);
    }

    private enum TokenContract { HTTP_ACCESS, EXCHANGE, LEGACY_ACCESS }

    private static IDaaSTokenResponse validate(IDaaSTokenResponse token, Instant started, TokenContract contract, Clock clock) {
        if (token == null || StringUtil.isBlank(token.accessToken) || StringUtil.isBlank(token.tokenType)) {
            throw invalid("Missing access_token or token_type");
        }
        if (contract == TokenContract.EXCHANGE && StringUtil.isBlank(token.issuedTokenType)) {
            throw invalid("Missing issued_token_type");
        }
        boolean bearer = HttpConstants.BEARER.equalsIgnoreCase(token.tokenType);
        boolean access = contract != TokenContract.EXCHANGE || OAuth2Constants.ACCESS_TOKEN_TYPE.equals(token.issuedTokenType);
        // The original plugin and disk formats use zero for an absent relative lifetime.
        boolean absoluteOnly = contract == TokenContract.LEGACY_ACCESS && token.expiresIn == 0 && token.expiresAt > 0;
        if (access && (!bearer || (token.expiresIn <= 0 && !absoluteOnly))) {
            throw invalid("Expected a Bearer access token with positive expires_in");
        }
        if (token.expiresIn < 0 || token.expiresAt < 0 || token.expiresAt > Instant.MAX.getEpochSecond()) {
            throw invalid("Invalid token lifetime");
        }
        if (bearer) {
            token.tokenType = HttpConstants.BEARER;
        }
        if (token.expiresIn > 0) {
            long deadline;
            try {
                deadline = started.plusSeconds(token.expiresIn).getEpochSecond();
            } catch (DateTimeException | ArithmeticException e) {
                throw invalid("Invalid expires_in");
            }
            token.expiresAt = token.expiresAt == 0 ? deadline : Math.min(token.expiresAt, deadline);
        }
        if (token.expiresAt > 0 && token.expiresAt <= clock.instant().getEpochSecond()) {
            throw invalid("Token has expired");
        }
        return token;
    }

    private static CredentialException invalid(String message) {
        return new CredentialException("InvalidTokenResponse", message);
    }

    public IDaaSTokenResponse() {
    }

    @Override
    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    @Override
    public String getTokenType() {
        return tokenType;
    }

    public void setTokenType(String tokenType) {
        this.tokenType = tokenType;
    }

    @Override
    public String getIssuedTokenType() {
        return issuedTokenType;
    }

    public void setIssuedTokenType(String issuedTokenType) {
        this.issuedTokenType = issuedTokenType;
    }

    public long getExpiresIn() {
        return expiresIn;
    }

    public void setExpiresIn(long expiresIn) {
        this.expiresIn = expiresIn;
    }

    public long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(long expiresAt) {
        this.expiresAt = expiresAt;
    }

    @Override
    public String getIdToken() {
        return idToken;
    }

    public void setIdToken(String idToken) {
        this.idToken = idToken;
    }

    @Override
    public String getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    public boolean willSoonExpire() {
        return willSoonExpire(Instant.now());
    }

    /**
     * Uses the original relative lifetime for the early-refresh threshold. An absolute-only legacy
     * token has no original lifetime to scale; it reaches expiry at its deadline. Its cache schedules
     * prefetch from the remaining lifetime. A non-access exchange result can omit both fields.
     */
    public boolean willSoonExpire(Instant now) {
        if (expiresAt == 0 && expiresIn == 0 && !StringUtil.isBlank(issuedTokenType)
                && !OAuth2Constants.ACCESS_TOKEN_TYPE.equals(issuedTokenType)) {
            return false;
        }
        if (expiresIn == 0 && expiresAt > 0) return now.getEpochSecond() >= expiresAt;
        final double expireFact = 0.15;
        return this.expiresIn * expireFact > (this.expiresAt - now.getEpochSecond());
    }
}

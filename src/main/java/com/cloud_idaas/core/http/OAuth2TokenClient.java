package com.cloud_idaas.core.http;

import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.domain.DeviceCodeResponse;
import com.cloud_idaas.core.domain.constants.ClientAssertionType;
import com.cloud_idaas.core.domain.constants.HttpConstants;
import com.cloud_idaas.core.domain.constants.OAuth2Constants;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.util.JSONUtil;
import com.cloud_idaas.core.util.StringUtil;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** OAuth token operations sharing one provider's immutable transport and time source. */
public final class OAuth2TokenClient {

    private static final String DEFAULT_GRANT_TYPE = OAuth2Constants.CLIENT_CREDENTIALS_GRANT_TYPE_VALUE;

    private static final String AUTHORIZATION_PENDING = "authorization_pending";

    private static final String SLOW_DOWN = "slow_down";
    private static final long DEVICE_WAIT_LIMIT_SECONDS = 180;

    private final HttpClient httpClient;
    private final Clock clock;

    public OAuth2TokenClient(HttpClient transport, Clock clock) {
        this.httpClient = HttpClientFactory.forProvider(transport);
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
    }

    public IDaaSTokenResponse getTokenWithClientSecretBasic(String clientId, String clientSecret,
                                                                   String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postBasicTokenEndpoint(formBody, tokenEndpoint, clientId, clientSecret);
    }

    public IDaaSTokenResponse getTokenWithClientSecretPost(String clientId, String clientSecret,
                                                                  String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.CLIENT_SECRET, Collections.singletonList(OAuth2TokenUtil.requireClientSecret(clientSecret)));
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public IDaaSTokenResponse postTokenEndpoint(Map<String, List<String>> formBody, String tokenEndpoint) {
        return sendTokenForm(formBody, tokenEndpoint, null);
    }

    /** Sends a token form with Basic credentials carried exclusively in the Authorization header. */
    public IDaaSTokenResponse postBasicTokenEndpoint(Map<String, List<String>> formBody,
            String tokenEndpoint, String clientId, String clientSecret) {
        if (formBody.containsKey(OAuth2Constants.CLIENT_ID) || formBody.containsKey(OAuth2Constants.CLIENT_SECRET)) {
            throw new IllegalArgumentException("Basic credentials belong in the Authorization header");
        }
        if (formBody.containsKey(OAuth2Constants.CLIENT_ASSERTION) || formBody.containsKey(OAuth2Constants.CLIENT_ASSERTION_TYPE)) {
            throw new IllegalArgumentException("client_assertion is incompatible with Basic authentication");
        }
        if (StringUtil.isBlank(clientId)) {
            throw new CredentialException("ClientIdNotFound", "Basic authentication requires a client ID");
        }
        // EIAM compares the decoded UTF-8 payload directly with clientId + ":" + secret.
        String credentials = clientId + ":" + OAuth2TokenUtil.requireClientSecret(clientSecret);
        String authorization = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return sendTokenForm(formBody, tokenEndpoint, authorization);
    }

    private IDaaSTokenResponse sendTokenForm(Map<String, List<String>> formBody, String tokenEndpoint, String authorization) {
        try {
            return requestTokenForm(formBody, tokenEndpoint, authorization);
        } catch (ClientException e) {
            // Preserve the one-shot API's null result for either retryable device grant response.
            if (Collections.singletonList(OAuth2Constants.DEVICE_CODE_GRANT_TYPE_VALUE).equals(formBody.get(OAuth2Constants.GRANT_TYPE))
                    && (AUTHORIZATION_PENDING.equals(e.getErrorCode()) || SLOW_DOWN.equals(e.getErrorCode()))) {
                return null;
            }
            throw e;
        }
    }

    private IDaaSTokenResponse requestTokenForm(Map<String, List<String>> formBody, String tokenEndpoint, String authorization) {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put(HttpConstants.CONTENT_TYPE_HEADER, Collections.singletonList(ContentType.FORM.getType()));
        if (authorization != null) {
            headers.put(HttpConstants.AUTHORIZATION_HEADER, Collections.singletonList(authorization));
        }
        HttpRequest httpRequest = new HttpRequest.Builder()
                .url(tokenEndpoint)
                .httpMethod(HttpMethod.POST)
                .headers(headers)
                .formBody(formBody)
                .contentType(ContentType.FORM)
                .build();
        List<String> grant = formBody.get(OAuth2Constants.GRANT_TYPE);
        Instant started = clock.instant();
        HttpResponse response = httpClient.send(httpRequest);
        if (Collections.singletonList(OAuth2Constants.REFRESH_TOKEN_GRANT_TYPE_VALUE).equals(grant)
                && StringUtil.isBlank(response.getBody())) {
            throw new CredentialException("EmptyRefreshTokenResponse", "Refresh token response is empty");
        }
        IDaaSTokenResponse token = parseToken(response.getBody());
        if (Collections.singletonList(OAuth2Constants.TOKEN_EXCHANGE_GRANT_TYPE_VALUE).equals(grant)) {
            return IDaaSTokenResponse.validateExchange(token, started, clock);
        }
        return IDaaSTokenResponse.validateAccessToken(token, started, clock);
    }

    private static IDaaSTokenResponse parseToken(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            for (String field : Arrays.asList("expires_in", "expires_at")) {
                JsonElement value = json.get(field);
                if (value != null && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                        || value.getAsBigDecimal().longValueExact() <= 0)) {
                    throw new CredentialException("InvalidTokenResponse", "Invalid " + field);
                }
            }
            for (String field : Arrays.asList("access_token", "token_type", "issued_token_type", "scope")) {
                JsonElement value = json.get(field);
                if (value != null && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())) {
                    throw new CredentialException("InvalidTokenResponse", "Invalid " + field);
                }
            }
            return JSONUtil.parseObject(body, IDaaSTokenResponse.class);
        } catch (CredentialException e) {
            throw e;
        } catch (RuntimeException e) {
            // JSON exceptions can include credentials. Keep the public failure independent of the body.
            throw new CredentialException("InvalidTokenResponse", "Invalid OAuth token response");
        }
    }

    public IDaaSTokenResponse getTokenWithClientAssertion(String clientId, String clientAssertion,
                                                                 String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.OAUTH_JWT_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(clientAssertion));
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public IDaaSTokenResponse getTokenWithPCA(String clientId, String applicationFederatedCredentialName,
                                                     String clientX509Certificate, String x509CertChains, String clientAssertion,
                                                     String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.PRIVATE_CA_JWT_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(clientAssertion));
        formBody.put(OAuth2Constants.CLIENT_X509_CERTIFICATE, Collections.singletonList(clientX509Certificate));
        formBody.put(OAuth2Constants.X509_CERT_CHAINS, Collections.singletonList(x509CertChains));
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public IDaaSTokenResponse getTokenWithPKCS7AttestedDocument(String clientId, String applicationFederatedCredentialName,
                                                                       String pkcs7AttestedDocument,
                                                                       String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.PKCS7_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(pkcs7AttestedDocument));
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public IDaaSTokenResponse getTokenWithOIDCFederatedCredential(String clientId, String applicationFederatedCredentialName,
                                                                         String oidcToken,
                                                                         String tokenEndpoint, String scope) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.OIDC_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(oidcToken));
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(DEFAULT_GRANT_TYPE));
        formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    /** Starts device authorization. A null or blank scope requests the server default. */
    public DeviceCodeResponse getDeviceCode(String clientId, String scope, String deviceAuthorization){
        requireDeviceClientId(clientId);
        Map<String, List<String>> headers = new HashMap<>();
        headers.put(HttpConstants.CONTENT_TYPE_HEADER, Collections.singletonList(ContentType.FORM.getType()));
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        if (StringUtil.isNotBlank(scope)) {
            formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        }
        HttpRequest request = new HttpRequest.Builder()
                .url(deviceAuthorization)
                .httpMethod(HttpMethod.POST)
                .headers(headers)
                .formBody(formBody)
                .contentType(ContentType.FORM)
                .build();
        Instant started = clock.instant();
        HttpResponse httpResponse = httpClient.send(request);
        String body = httpResponse == null ? null : httpResponse.getBody();
        if (body == null) throw invalidDeviceResponse();

        DeviceCodeResponse device;
        try {
            JsonElement document = JsonParser.parseString(body);
            if (!document.isJsonObject()) throw invalidDeviceResponse();
            JsonObject json = document.getAsJsonObject();
            for (String field : Arrays.asList("device_code", "user_code", "verification_uri", "verification_uri_complete")) {
                JsonElement value = json.get(field);
                if (value != null && !value.isJsonNull() && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())) {
                    throw invalidDeviceResponse();
                }
            }
            device = JSONUtil.parseObject(body, DeviceCodeResponse.class);
        } catch (JsonParseException | NumberFormatException invalid) {
            // Parser errors may contain device or user codes.
            throw invalidDeviceResponse();
        }
        if (device == null) throw invalidDeviceResponse();
        Instant now = clock.instant();
        if (device.getExpiresIn() != null && (device.getExpiresIn() <= 0
                || Duration.between(started, now).getSeconds() >= device.getExpiresIn())) {
            throw invalidDeviceResponse();
        }
        if (device.getExpiresAt() != null && (device.getExpiresAt() <= 0 || device.getExpiresAt() <= now.getEpochSecond())) {
            throw invalidDeviceResponse();
        }
        String manual = device.getVerificationUri();
        String complete = device.getVerificationUriComplete();
        if (StringUtil.isBlank(device.getDeviceCode()) || (complete == null && (manual == null || StringUtil.isBlank(device.getUserCode())))
                || (device.getInterval() != null && device.getInterval() <= 0)) {
            throw invalidDeviceResponse();
        }
        if (manual != null) validateDeviceVerificationUri(manual);
        if (complete != null) validateDeviceVerificationUri(complete);
        return device;
    }

    private static void validateDeviceVerificationUri(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException invalid) {
            // The URL can contain a user code.
            throw invalidDeviceResponse();
        }
        if (uri.getHost() == null || !"https".equalsIgnoreCase(uri.getScheme())) {
            throw invalidDeviceResponse();
        }
    }

    private static CredentialException invalidDeviceResponse() {
        return new CredentialException("InvalidDeviceCodeResponse", "Invalid OAuth device authorization response");
    }

    public IDaaSTokenResponse getTokenByDeviceCode(String clientId, String deviceCode, String tokenEndpoint) {
        return postTokenEndpoint(deviceTokenForm(clientId, deviceCode), tokenEndpoint);
    }

    private static void requireDeviceClientId(String clientId) {
        if (StringUtil.isBlank(clientId)) {
            throw new IllegalArgumentException("Device authorization requires a client ID");
        }
    }

    private static Map<String, List<String>> deviceTokenForm(String clientId, String deviceCode) {
        requireDeviceClientId(clientId);
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(OAuth2Constants.DEVICE_CODE_GRANT_TYPE_VALUE));
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.DEVICE_CODE, Collections.singletonList(deviceCode));
        return formBody;
    }

    /** Displays a device authorization prompt and polls its token endpoint until the earlier of device code expiry and the SDK's 180-second wait limit. */
    public IDaaSTokenResponse authorizeDevice(String clientId, String scope, String deviceEndpoint, String tokenEndpoint,
            Consumer<DeviceCodeResponse> prompt) throws InterruptedException {
        return authorizeDevice(clientId, scope, deviceEndpoint, tokenEndpoint, prompt, TimeUnit.NANOSECONDS::sleep);
    }

    @FunctionalInterface
    interface PollWait {
        void sleep(long nanos) throws InterruptedException;
    }

    IDaaSTokenResponse authorizeDevice(String clientId, String scope, String deviceEndpoint, String tokenEndpoint,
            Consumer<DeviceCodeResponse> prompt, PollWait wait) throws InterruptedException {
        Instant started = clock.instant();
        DeviceCodeResponse device = getDeviceCode(clientId, scope, deviceEndpoint);
        long lifetime = device.getExpiresIn() == null ? DEVICE_WAIT_LIMIT_SECONDS
                : Math.min(DEVICE_WAIT_LIMIT_SECONDS, device.getExpiresIn());
        Instant deadline = started.plusSeconds(lifetime);
        if (device.getExpiresAt() != null && device.getExpiresAt() <= deadline.getEpochSecond()) {
            deadline = Instant.ofEpochSecond(device.getExpiresAt());
        }
        long interval = device.getInterval() == null ? 5 : device.getInterval();
        Map<String, List<String>> form = deviceTokenForm(clientId, device.getDeviceCode());
        prompt.accept(device);
        while (true) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            if (remaining.isZero() || remaining.isNegative()) break;
            wait.sleep(Math.min(TimeUnit.SECONDS.toNanos(interval), remaining.toNanos()));
            if (!clock.instant().isBefore(deadline)) break;
            try {
                return requestTokenForm(form, tokenEndpoint, null);
            } catch (ClientException e) {
                if (SLOW_DOWN.equals(e.getErrorCode())) {
                    interval += 5;
                } else if (!AUTHORIZATION_PENDING.equals(e.getErrorCode())) {
                    throw e;
                }
            }
        }
        throw new CredentialException("DeviceAuthorizationTimeout", "Timed out waiting for device authorization");
    }

    public IDaaSTokenResponse refreshToken(String clientId, String refreshToken, String tokenEndpoint) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(OAuth2Constants.REFRESH_TOKEN_GRANT_TYPE_VALUE));
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.REFRESH_TOKEN_PARAMETER, Collections.singletonList(refreshToken));
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public IDaaSTokenResponse getTokenWithPlugin(String pluginName, String scope){
        Instant started = clock.instant();
        return IDaaSTokenResponse.validatePluginAccessToken(
                IDaaSCredentialProviderFactory.requestPluginCredential(pluginName, scope), started, clock);
    }

}

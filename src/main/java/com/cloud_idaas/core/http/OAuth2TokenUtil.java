package com.cloud_idaas.core.http;

import com.cloud_idaas.core.credential.IDaaSTokenResponse;
import com.cloud_idaas.core.domain.DeviceCodeResponse;
import com.cloud_idaas.core.domain.constants.ClientAssertionType;
import com.cloud_idaas.core.domain.constants.OAuth2Constants;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.util.StringUtil;

import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class OAuth2TokenUtil {

    private static final OAuth2TokenClient DEFAULT = new OAuth2TokenClient(null, Clock.systemUTC());

    public static IDaaSTokenResponse getTokenWithClientSecretBasic(String clientId, String clientSecret,
                                                                   String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithClientSecretBasic(clientId, clientSecret, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithClientSecretBasic(String clientId, String clientSecret,
                                                                   String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithClientSecretBasic(clientId, clientSecret, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithClientSecretPost(String clientId, String clientSecret,
                                                                  String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithClientSecretPost(clientId, clientSecret, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithClientSecretPost(String clientId, String clientSecret,
                                                                  String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithClientSecretPost(clientId, clientSecret, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse postTokenEndpoint(Map<String, List<String>> formBody, String tokenEndpoint) {
        return DEFAULT.postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse postTokenEndpoint(Map<String, List<String>> formBody, String tokenEndpoint, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse postBasicTokenEndpoint(Map<String, List<String>> formBody,
            String tokenEndpoint, String clientId, String clientSecret) {
        return DEFAULT.postBasicTokenEndpoint(formBody, tokenEndpoint, clientId, clientSecret);
    }

    /** Sends a Basic-authenticated form through the supplied transport. */
    public static IDaaSTokenResponse postBasicTokenEndpoint(Map<String, List<String>> formBody,
            String tokenEndpoint, String clientId, String clientSecret, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .postBasicTokenEndpoint(formBody, tokenEndpoint, clientId, clientSecret);
    }

    public static String requireClientSecret(String value) {
        if (StringUtil.isBlank(value)) {
            throw new CredentialException("ClientSecretNotFound", "Client secret is missing or blank");
        }
        return value;
    }

    public static IDaaSTokenResponse getTokenWithClientAssertion(String clientId, String clientAssertion,
                                                                 String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithClientAssertion(clientId, clientAssertion, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithClientAssertion(String clientId, String clientAssertion,
                                                                 String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithClientAssertion(clientId, clientAssertion, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithPCA(String clientId, String applicationFederatedCredentialName,
                                                     String clientX509Certificate, String x509CertChains, String clientAssertion,
                                                     String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithPCA(clientId, applicationFederatedCredentialName, clientX509Certificate, x509CertChains, clientAssertion, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithPCA(String clientId, String applicationFederatedCredentialName,
                                                     String clientX509Certificate, String x509CertChains, String clientAssertion,
                                                     String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithPCA(clientId, applicationFederatedCredentialName, clientX509Certificate, x509CertChains, clientAssertion, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithPKCS7AttestedDocument(String clientId, String applicationFederatedCredentialName,
                                                                       String pkcs7AttestedDocument,
                                                                       String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithPKCS7AttestedDocument(clientId, applicationFederatedCredentialName, pkcs7AttestedDocument, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithPKCS7AttestedDocument(String clientId, String applicationFederatedCredentialName,
                                                                       String pkcs7AttestedDocument,
                                                                       String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithPKCS7AttestedDocument(clientId, applicationFederatedCredentialName, pkcs7AttestedDocument, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithOIDCFederatedCredential(String clientId, String applicationFederatedCredentialName,
                                                                         String oidcToken,
                                                                         String tokenEndpoint, String scope) {
        return DEFAULT.getTokenWithOIDCFederatedCredential(clientId, applicationFederatedCredentialName, oidcToken, tokenEndpoint, scope);
    }

    public static IDaaSTokenResponse getTokenWithOIDCFederatedCredential(String clientId, String applicationFederatedCredentialName,
                                                                         String oidcToken,
                                                                         String tokenEndpoint, String scope, HttpClient httpClient) {
        return new OAuth2TokenClient(java.util.Objects.requireNonNull(httpClient, "httpClient"), Clock.systemUTC())
                .getTokenWithOIDCFederatedCredential(clientId, applicationFederatedCredentialName, oidcToken, tokenEndpoint, scope);
    }

    public static DeviceCodeResponse getDeviceCode(String clientId, String scope, String deviceAuthorization) {
        return DEFAULT.getDeviceCode(clientId, scope, deviceAuthorization);
    }

    public static IDaaSTokenResponse getTokenByDeviceCode(String clientId, String deviceCode, String tokenEndpoint) {
        return DEFAULT.getTokenByDeviceCode(clientId, deviceCode, tokenEndpoint);
    }

    public static IDaaSTokenResponse refreshToken(String clientId, String refreshToken, String tokenEndpoint) {
        return DEFAULT.refreshToken(clientId, refreshToken, tokenEndpoint);
    }

    public static IDaaSTokenResponse getTokenWithPlugin(String pluginName, String scope) {
        return DEFAULT.getTokenWithPlugin(pluginName, scope);
    }

    public static IDaaSTokenResponse tokenExchangeWithClientSecretBasic(String clientId, String clientSecret,
                                                                        String subjectToken, String subjectTokenType, String requestedTokenType,
                                                                        String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postBasicTokenEndpoint(formBody, tokenEndpoint, clientId, clientSecret);
    }

    public static IDaaSTokenResponse tokenExchangeWithClientSecretPost(String clientId, String clientSecret,
                                                                       String subjectToken, String subjectTokenType, String requestedTokenType,
                                                                       String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.CLIENT_SECRET, Collections.singletonList(requireClientSecret(clientSecret)));
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse tokenExchangeWithClientAssertion(String clientId, String clientAssertion,
                                                                      String subjectToken, String subjectTokenType, String requestedTokenType,
                                                                      String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.OAUTH_JWT_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(clientAssertion));
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse tokenExchangeWithPCA(String clientId, String applicationFederatedCredentialName,
                                                          String clientX509Certificate, String x509CertChains, String clientAssertion,
                                                          String subjectToken, String subjectTokenType, String requestedTokenType,
                                                          String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.PRIVATE_CA_JWT_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(clientAssertion));
        formBody.put(OAuth2Constants.CLIENT_X509_CERTIFICATE, Collections.singletonList(clientX509Certificate));
        formBody.put(OAuth2Constants.X509_CERT_CHAINS, Collections.singletonList(x509CertChains));
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse tokenExchangeWithPKCS7AttestedDocument(String clientId, String applicationFederatedCredentialName, String pkcs7AttestedDocument,
                                                                            String subjectToken, String subjectTokenType, String requestedTokenType,
                                                                            String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.PKCS7_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(pkcs7AttestedDocument));
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    public static IDaaSTokenResponse tokenExchangeWithOIDCFederatedCredential(String clientId, String applicationFederatedCredentialName, String oidcToken,
                                                                              String subjectToken, String subjectTokenType, String requestedTokenType,
                                                                              String tokenEndpoint, String scope, String actorToken, String actorTokenType) {
        Map<String, List<String>> formBody = new HashMap<>();
        formBody.put(OAuth2Constants.CLIENT_ID, Collections.singletonList(clientId));
        formBody.put(OAuth2Constants.APPLICATION_FEDERATED_CREDENTIAL_NAME, Collections.singletonList(applicationFederatedCredentialName));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION_TYPE, Collections.singletonList(ClientAssertionType.OIDC_BEARER));
        formBody.put(OAuth2Constants.CLIENT_ASSERTION, Collections.singletonList(oidcToken));
        addTokenExchangeFormBody(formBody, subjectToken, subjectTokenType, requestedTokenType, scope, actorToken, actorTokenType);
        return postTokenEndpoint(formBody, tokenEndpoint);
    }

    private static void addTokenExchangeFormBody(Map<String, List<String>> formBody, String subjectToken,
                                                 String subjectTokenType, String requestedTokenType, String scope,
                                                 String actorToken, String actorTokenType){
        if (StringUtil.isBlank(subjectToken) || StringUtil.isBlank(subjectTokenType)) {
            throw new IllegalArgumentException("subject_token and subject_token_type are required");
        }
        if ((actorToken == null) != (actorTokenType == null)
                || (actorToken != null && (StringUtil.isBlank(actorToken) || StringUtil.isBlank(actorTokenType)))) {
            throw new IllegalArgumentException("actor_token and actor_token_type must be supplied together and be nonblank");
        }
        formBody.put(OAuth2Constants.GRANT_TYPE, Collections.singletonList(OAuth2Constants.TOKEN_EXCHANGE_GRANT_TYPE_VALUE));
        formBody.put(OAuth2Constants.SUBJECT_TOKEN, Collections.singletonList(subjectToken));
        formBody.put(OAuth2Constants.SUBJECT_TOKEN_TYPE, Collections.singletonList(subjectTokenType));
        if (requestedTokenType != null) {
            formBody.put(OAuth2Constants.REQUESTED_TOKEN_TYPE, Collections.singletonList(requestedTokenType));
        }
        if (scope != null) formBody.put(OAuth2Constants.SCOPE, Collections.singletonList(scope));
        if (actorToken != null) {
            formBody.put(OAuth2Constants.ACTOR_TOKEN, Collections.singletonList(actorToken));
            formBody.put(OAuth2Constants.ACTOR_TOKEN_TYPE, Collections.singletonList(actorTokenType));
        }
    }
}

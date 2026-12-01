package com.cloud_idaas.core.implementation.authentication.pkcs7;

import com.cloud_idaas.core.cache.RefreshResult;
import com.cloud_idaas.core.domain.constants.HttpConstants;
import com.cloud_idaas.core.exception.EncodingException;
import com.cloud_idaas.core.exception.CredentialException;
import com.cloud_idaas.core.http.*;
import com.cloud_idaas.core.implementation.AbstractRefreshedCredentialProvider;
import com.cloud_idaas.core.provider.Pkcs7AttestedDocumentProvider;
import com.cloud_idaas.core.util.JSONUtil;
import com.cloud_idaas.core.util.StringUtil;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Duration;
import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AlibabaCloudEcsAttestedDocumentProvider extends AbstractRefreshedCredentialProvider<String> implements Pkcs7AttestedDocumentProvider {

    private static final String ECS_META_SERVER_PKCS7_TOKEN_URL = "http://100.100.100.200/latest/api/token";

    private static final String ECS_META_SERVER_PKCS7_URL_TEMPLATE = "http://100.100.100.200/latest/dynamic/instance-identity/pkcs7?audience=%s";

    private final String metaServerUrlTemplate;

    private String idaasInstanceId;

    private transient long signingTime;

    private long defaultDocumentEffectiveSeconds = 3600L;

    private final HttpClient httpClient;

    protected AlibabaCloudEcsAttestedDocumentProvider(AlibabaCloudEcsAttestedDocumentProviderBuilder builder) {
        super(builder);
        this.httpClient = HttpClientFactory.forProvider(builder.httpClient);
        this.signingTime = getNow();
        this.metaServerUrlTemplate = builder.metaServerPkcs7UrlTemplate;
        this.idaasInstanceId = builder.idaasInstanceId;
        this.defaultDocumentEffectiveSeconds = builder.defaultDocumentEffectiveSeconds;
    }

    public String getMetaServerUrlTemplate() {
        return metaServerUrlTemplate;
    }

    public String getIdaasInstanceId() {
        return idaasInstanceId;
    }

    public void setIdaasInstanceId(String idaasInstanceId) {
        this.idaasInstanceId = idaasInstanceId;
    }

    public long getSigningTime() {
        return signingTime;
    }

    public void setSigningTime(long signingTime) {
        this.signingTime = signingTime;
    }

    public long getDefaultDocumentEffectiveSeconds() {
        return defaultDocumentEffectiveSeconds;
    }

    public void setDefaultDocumentEffectiveSeconds(long defaultDocumentEffectiveSeconds) {
        this.defaultDocumentEffectiveSeconds = defaultDocumentEffectiveSeconds;
    }

    @Override
    public String getAttestedDocument() {
        return this.getCachedResultSupplier().get();
    }

    private long getNow() {

        // Require timestamp in unix timestamp format, unit in seconds
        return clock.instant().getEpochSecond();
    }

    @Override
    public RefreshResult<String> refreshCredential() {
        Map<String, Object> audienceValue = new HashMap<>();
        audienceValue.put("aud", this.idaasInstanceId);
        long signedAt = getNow();
        long effectiveSeconds = defaultDocumentEffectiveSeconds;
        this.signingTime = signedAt;
        audienceValue.put("signingTime", signedAt);
        final String audienceParameterValue;
        try {
            audienceParameterValue = URLEncoder.encode(JSONUtil.toJSONString(audienceValue), StandardCharsets.UTF_8.toString());
        } catch (UnsupportedEncodingException e) {
            throw new EncodingException(e.getMessage(),  e);
        }
        Map<String, List<String>> tokenHeaders = new HashMap<>();
        tokenHeaders.put(HttpConstants.X_ALIYUN_ECS_METADATA_TOKEN_TTL_SECONDS, Collections.singletonList(String.valueOf(effectiveSeconds)));
        HttpRequest tokenRequest = new HttpRequest.Builder()
                .url(ECS_META_SERVER_PKCS7_TOKEN_URL)
                .httpMethod(HttpMethod.PUT)
                .headers(tokenHeaders)
                .redactErrorBody(true)
                .build();
        HttpResponse tokenResponse = httpClient.send(tokenRequest);
        String token = tokenResponse.getBody();
        if (token != null) token = token.trim();
        if (StringUtil.isBlank(token)) {
            throw new CredentialException("EmptyEcsMetadataToken", "ECS returned an empty session token");
        }
        Map<String, List<String>> docHeaders = new HashMap<>();
        docHeaders.put(HttpConstants.X_ALIYUN_ECS_METADATA_TOKEN, Collections.singletonList(token));
        HttpRequest docRequest= new HttpRequest.Builder()
                .url(String.format(this.metaServerUrlTemplate, audienceParameterValue))
                .httpMethod(HttpMethod.GET)
                .headers(docHeaders)
                .redactErrorBody(true)
                .build();
        HttpResponse docResponse = httpClient.send(docRequest);
        String document = docResponse.getBody();
        if (StringUtil.isBlank(document)) {
            throw new CredentialException("EmptyEcsIdentityDocument", "ECS returned an empty identity document");
        }
        document = document.trim();
        if (!document.startsWith("-----BEGIN ")) {
            // Preserve PEM delimiters and their line structure. Bare Base64 can be line-wrapped.
            document = document.replaceAll("\\s+", "");
        }
        // EIAM checks the signingTime embedded in audience against the trust-source policy.
        // Bound local reuse by the configured duration from that same signed timestamp.
        Duration cacheLifetime = Duration.ofSeconds(effectiveSeconds);
        Instant start = Instant.ofEpochSecond(signedAt);
        Instant cacheDeadline = start.plus(cacheLifetime);
        return RefreshResult.builder(document)
                .prefetchTime(start.plus(cacheLifetime.dividedBy(2)))
                .staleTime(cacheDeadline.minus(cacheLifetime.dividedBy(5)))
                .expiresAt(cacheDeadline)
                .build();
    }

    public static AlibabaCloudEcsAttestedDocumentProviderBuilder builder() {
        return AlibabaCloudEcsAttestedDocumentProviderBuilder.anAlibabaCloudEcsAttestedDocumentProvider();
    }

    public static final class AlibabaCloudEcsAttestedDocumentProviderBuilder
            extends AbstractRefreshedCredentialProvider.BuilderImpl<AlibabaCloudEcsAttestedDocumentProvider, AlibabaCloudEcsAttestedDocumentProviderBuilder> {

        private String metaServerPkcs7UrlTemplate = ECS_META_SERVER_PKCS7_URL_TEMPLATE;
        private String idaasInstanceId;
        private long defaultDocumentEffectiveSeconds = 3600L;

        private HttpClient httpClient;

        public AlibabaCloudEcsAttestedDocumentProviderBuilder httpClient(HttpClient value) {
            if (value == null) throw new IllegalArgumentException("httpClient cannot be null");
            this.httpClient = value;
            return this;
        }

        public AlibabaCloudEcsAttestedDocumentProviderBuilder clock(Clock value) {
            return withClock(value);
        }

        private AlibabaCloudEcsAttestedDocumentProviderBuilder() {}

        private static AlibabaCloudEcsAttestedDocumentProviderBuilder anAlibabaCloudEcsAttestedDocumentProvider() {return new AlibabaCloudEcsAttestedDocumentProviderBuilder();}

        public AlibabaCloudEcsAttestedDocumentProviderBuilder metaServerPkcs7UrlTemplate(String metaServerPkcs7UrlTemplate) {
            if (StringUtil.isEmpty(metaServerPkcs7UrlTemplate)) {
                throw new IllegalArgumentException("metaServerUrl cannot be empty");
            }

            this.metaServerPkcs7UrlTemplate = metaServerPkcs7UrlTemplate;
            return this;
        }

        public AlibabaCloudEcsAttestedDocumentProviderBuilder idaasInstanceId(String idaasInstanceId) {
            if (StringUtil.isEmpty(idaasInstanceId)) {
                throw new IllegalArgumentException("idaasInstanceId cannot be empty");
            }

            this.idaasInstanceId = idaasInstanceId;
            return this;
        }

        public AlibabaCloudEcsAttestedDocumentProviderBuilder defaultDocumentEffectiveSeconds(long defaultDocumentEffectiveSeconds) {
            if (defaultDocumentEffectiveSeconds <= 1200 || defaultDocumentEffectiveSeconds > 1314000) {
                throw new IllegalArgumentException("defaultDocumentEffectiveSeconds must be greater than 1200 and less than 1314000");
            }

            this.defaultDocumentEffectiveSeconds = defaultDocumentEffectiveSeconds;
            return this;
        }

        public AlibabaCloudEcsAttestedDocumentProvider build() {
            return new AlibabaCloudEcsAttestedDocumentProvider(this);
        }
    }
}

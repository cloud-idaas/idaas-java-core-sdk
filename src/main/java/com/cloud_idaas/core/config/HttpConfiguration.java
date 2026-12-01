package com.cloud_idaas.core.config;

import java.io.Serializable;
import java.util.Objects;
import javax.net.ssl.X509TrustManager;
import com.cloud_idaas.core.http.HttpClient;
import com.cloud_idaas.core.domain.constants.ErrorCode;

public class HttpConfiguration implements Serializable {

    private static final long serialVersionUID = 785896788594865623L;

    private int connectTimeout = 5000;

    private int readTimeout = 10000;

    private boolean unsafeIgnoreSSLCert;
    // Old files could contain this previously inert flag. The explicit process-local opt-in is deliberately not a bean property.
    private transient boolean unsafeTestOverride;

    private Boolean userAgentHostnameEnabled;
    private String userAgentOverride;
    private String userAgentHostname;
    private String userAgentApplicationName;
    private String userAgentApplicationVersion;
    private String userAgentDeploymentEnvironment;
    // The live objects are process-local. Preserve the requirement across JSON and Java serialization.
    private boolean requiresHttpClient;
    private boolean requiresTrustManager;
    private transient HttpClient httpClient;
    private transient X509TrustManager trustManager;

    public HttpConfiguration() {
    }

    public int getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(int connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public int getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(int readTimeout) {
        this.readTimeout = readTimeout;
    }

    public boolean getUnsafeIgnoreSSLCert() {
        return unsafeIgnoreSSLCert;
    }

    /** Legacy bean property. Setting it cannot authorize a TLS bypass. */
    public void setUnsafeIgnoreSSLCert(boolean unsafeIgnoreSSLCert) {
        this.unsafeIgnoreSSLCert = unsafeIgnoreSSLCert;
        this.unsafeTestOverride = false;
    }

    /** Explicitly disables built-in certificate and hostname checks for local tests only. */
    public void disableTlsVerificationForTesting() {
        this.unsafeIgnoreSSLCert = true;
        this.unsafeTestOverride = true;
    }

    public boolean getUserAgentHostnameEnabled() {
        return !Boolean.FALSE.equals(userAgentHostnameEnabled);
    }

    public void setUserAgentHostnameEnabled(boolean userAgentHostnameEnabled) {
        this.userAgentHostnameEnabled = userAgentHostnameEnabled;
    }

    /** Optional full User-Agent for requests that do not supply their own header. */
    public String getUserAgentOverride() { return userAgentOverride; }

    public void setUserAgentOverride(String value) {
        this.userAgentOverride = value;
    }

    public String getUserAgentHostname() {
        return userAgentHostname;
    }

    public void setUserAgentHostname(String userAgentHostname) {
        this.userAgentHostname = userAgentHostname;
    }

    public String getUserAgentApplicationName() {
        return userAgentApplicationName;
    }

    public void setUserAgentApplicationName(String userAgentApplicationName) {
        this.userAgentApplicationName = userAgentApplicationName;
    }

    public String getUserAgentApplicationVersion() {
        return userAgentApplicationVersion;
    }

    public void setUserAgentApplicationVersion(String userAgentApplicationVersion) {
        this.userAgentApplicationVersion = userAgentApplicationVersion;
    }

    public String getUserAgentDeploymentEnvironment() {
        return userAgentDeploymentEnvironment;
    }

    public void setUserAgentDeploymentEnvironment(String userAgentDeploymentEnvironment) {
        this.userAgentDeploymentEnvironment = userAgentDeploymentEnvironment;
    }

    public HttpClient getHttpClient() {
        return httpClient;
    }

    /**
     * Uses this transport for token, exchange, and built-in metadata calls. Configure its own TLS and timeouts.
     * After a Java or JSON round trip, supply the transport again before using the restored configuration.
     */
    public void setHttpClient(HttpClient httpClient) {
        this.httpClient = httpClient;
        this.requiresHttpClient = httpClient != null;
    }

    public X509TrustManager getTrustManager() {
        return trustManager;
    }

    /**
     * Supplies trust anchors for the built-in TLS client. Hostname verification remains enabled.
     * After a Java or JSON round trip, supply the trust manager again before use.
     */
    public void setTrustManager(X509TrustManager trustManager) {
        this.trustManager = trustManager;
        this.requiresTrustManager = trustManager != null;
    }

    /** Compares settings that affect the effective SDK-managed transport. */
    public boolean sameTransportSettings(HttpConfiguration other) {
        return other != null && connectTimeout == other.connectTimeout && readTimeout == other.readTimeout
                && unsafeIgnoreSSLCert == other.unsafeIgnoreSSLCert && httpClient == other.httpClient
                && trustManager == other.trustManager && getUserAgentHostnameEnabled() == other.getUserAgentHostnameEnabled()
                && Objects.equals(userAgentOverride, other.userAgentOverride)
                && Objects.equals(userAgentHostname, other.userAgentHostname)
                && Objects.equals(userAgentApplicationName, other.userAgentApplicationName)
                && Objects.equals(userAgentApplicationVersion, other.userAgentApplicationVersion)
                && Objects.equals(userAgentDeploymentEnvironment, other.userAgentDeploymentEnvironment);
    }

    public static HttpConfiguration copy(HttpConfiguration source) {
        if (source == null){
            return null;
        }
        UserAgentConfig.validateConfiguration(source);
        if ((source.requiresHttpClient && source.httpClient == null)
                || (source.requiresTrustManager && source.trustManager == null)) {
            throw new com.cloud_idaas.core.exception.ConfigException(ErrorCode.TRANSPORT_REINJECTION_REQUIRED.getCode(),
                    source.requiresHttpClient && source.httpClient == null
                            ? "Restore the configured HTTP client with setHttpClient before use"
                            : "Restore the configured TLS trust manager with setTrustManager before use");
        }
        if (source.unsafeIgnoreSSLCert && !source.unsafeTestOverride) {
            throw new com.cloud_idaas.core.exception.ConfigException(ErrorCode.UNSAFE_TLS_CONFIGURATION.getCode(),
                    "TLS bypass requires disableTlsVerificationForTesting(); remove unsafeIgnoreSSLCert from configuration files");
        }
        if (source.trustManager != null && source.unsafeIgnoreSSLCert) {
            throw new com.cloud_idaas.core.exception.ConfigException(ErrorCode.CONFLICTING_TLS_CONFIGURATION.getCode(),
                    "Choose either a trust manager or explicit test-only TLS bypass");
        }
        if (source.httpClient != null && (source.trustManager != null || source.unsafeIgnoreSSLCert)) {
            throw new com.cloud_idaas.core.exception.ConfigException(ErrorCode.CONFLICTING_TLS_CONFIGURATION.getCode(),
                    "Configure TLS directly on the injected transport");
        }
        HttpConfiguration httpConfiguration = new HttpConfiguration();
        httpConfiguration.setConnectTimeout(source.getConnectTimeout());
        httpConfiguration.setReadTimeout(source.getReadTimeout());
        httpConfiguration.unsafeIgnoreSSLCert = source.unsafeIgnoreSSLCert;
        httpConfiguration.unsafeTestOverride = source.unsafeTestOverride;
        httpConfiguration.userAgentHostnameEnabled = source.userAgentHostnameEnabled;
        httpConfiguration.setUserAgentOverride(source.getUserAgentOverride());
        httpConfiguration.userAgentHostname = source.userAgentHostname;
        httpConfiguration.userAgentApplicationName = source.userAgentApplicationName;
        httpConfiguration.userAgentApplicationVersion = source.userAgentApplicationVersion;
        httpConfiguration.userAgentDeploymentEnvironment = source.userAgentDeploymentEnvironment;
        httpConfiguration.setHttpClient(source.httpClient);
        httpConfiguration.setTrustManager(source.trustManager);
        return httpConfiguration;
    }
}

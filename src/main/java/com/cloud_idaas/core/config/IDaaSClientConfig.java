package com.cloud_idaas.core.config;

import com.cloud_idaas.core.cache.StaleValueBehavior;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

public class IDaaSClientConfig implements Serializable {

    private static final long serialVersionUID = 1001601574164658022L;

    private String idaasInstanceId;
    private String clientId;
    private String scope;
    private String issuer;
    private String tokenEndpoint;
    private String deviceAuthorizationEndpoint;
    private String developerApiEndpoint;
    private String openApiEndpoint;

    private IdentityAuthenticationConfiguration authnConfiguration;

    private HttpConfiguration httpConfiguration = new HttpConfiguration();
    // Older SDKs can skip an unknown String field, but cannot deserialize a new enum constant.
    private String staleValueBehavior = StaleValueBehavior.LENIENT.name();

    /** Defaults to LENIENT when omitted. An explicit null or unknown serialized spelling returns null and fails factory validation. */
    public StaleValueBehavior getStaleValueBehavior() {
        for (StaleValueBehavior policy : StaleValueBehavior.values()) {
            if (policy.name().equals(staleValueBehavior)) return policy;
        }
        return null;
    }

    public void setStaleValueBehavior(StaleValueBehavior staleValueBehavior) {
        this.staleValueBehavior = staleValueBehavior == null ? null : staleValueBehavior.name();
    }

    public IDaaSClientConfig() {
    }

    // Keep new serializable fields in sync with assign() and this list. GetField distinguishes old streams from explicit nulls.
    private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
        ObjectInputStream.GetField fields = input.readFields();
        idaasInstanceId = (String) fields.get("idaasInstanceId", null);
        clientId = (String) fields.get("clientId", null);
        scope = (String) fields.get("scope", null);
        issuer = (String) fields.get("issuer", null);
        tokenEndpoint = (String) fields.get("tokenEndpoint", null);
        deviceAuthorizationEndpoint = (String) fields.get("deviceAuthorizationEndpoint", null);
        developerApiEndpoint = (String) fields.get("developerApiEndpoint", null);
        openApiEndpoint = (String) fields.get("openApiEndpoint", null);
        authnConfiguration = (IdentityAuthenticationConfiguration) fields.get("authnConfiguration", null);
        httpConfiguration = fields.defaulted("httpConfiguration") ? new HttpConfiguration()
                : (HttpConfiguration) fields.get("httpConfiguration", null);
        // GetField supplies the default only when the stream predates the field.
        staleValueBehavior = (String) fields.get("staleValueBehavior", StaleValueBehavior.LENIENT.name());
    }

    public String getIdaasInstanceId() {
        return idaasInstanceId;
    }

    public void setIdaasInstanceId(String idaasInstanceId) {
        this.idaasInstanceId = idaasInstanceId;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public String getTokenEndpoint() {
        return tokenEndpoint;
    }

    public void setTokenEndpoint(String tokenEndpoint) {
        this.tokenEndpoint = tokenEndpoint;
    }

    public String getDeviceAuthorizationEndpoint() {
        return deviceAuthorizationEndpoint;
    }

    public void setDeviceAuthorizationEndpoint(String deviceAuthorizationEndpoint) {
        this.deviceAuthorizationEndpoint = deviceAuthorizationEndpoint;
    }

    public String getDeveloperApiEndpoint() {
        return developerApiEndpoint;
    }

    public void setDeveloperApiEndpoint(String developerApiEndpoint) {
        this.developerApiEndpoint = developerApiEndpoint;
    }

    public String getOpenApiEndpoint() {
        return openApiEndpoint;
    }

    public void setOpenApiEndpoint(String openApiEndpoint) {
        this.openApiEndpoint = openApiEndpoint;
    }

    public IdentityAuthenticationConfiguration getAuthnConfiguration() {
        return authnConfiguration;
    }

    public void setAuthnConfiguration(IdentityAuthenticationConfiguration authnConfiguration) {
        this.authnConfiguration = authnConfiguration;
    }

    public HttpConfiguration getHttpConfiguration() {
        return httpConfiguration;
    }

    public void setHttpConfiguration(HttpConfiguration httpConfiguration) {
        this.httpConfiguration = httpConfiguration;
    }

    public void assign(IDaaSClientConfig other) {
        if (other == null) {
            return;
        }
        this.idaasInstanceId = other.idaasInstanceId;
        this.clientId = other.clientId;
        this.staleValueBehavior = other.staleValueBehavior;
        this.scope = other.scope;
        this.issuer = other.issuer;
        this.tokenEndpoint = other.tokenEndpoint;
        this.deviceAuthorizationEndpoint = other.deviceAuthorizationEndpoint;
        this.developerApiEndpoint = other.developerApiEndpoint;
        this.openApiEndpoint = other.openApiEndpoint;
        if (other.authnConfiguration != null) {
            this.authnConfiguration = IdentityAuthenticationConfiguration.copy(other.getAuthnConfiguration());
        } else {
            this.authnConfiguration = null;
        }
        if (other.httpConfiguration != null){
            this.httpConfiguration = HttpConfiguration.copy(other.getHttpConfiguration());
        } else {
            this.httpConfiguration = null;
        }
    }


}

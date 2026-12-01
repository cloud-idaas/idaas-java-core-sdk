package com.cloud_idaas.core.provider;

import com.cloud_idaas.core.config.IDaaSClientConfig;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.UserAgentContext;
import java.util.List;

/** Immutable identity and permissions of a factory-created plugin request. Safe to pass to workers. */
public final class PluginCredentialRequest {
    private final HttpConfiguration httpConfiguration;
    private final List<String> userAgentComponents;
    private final String scope;
    private final String clientId;
    private final String idaasInstanceId;
    private final String developerApiEndpoint;
    private final String openApiEndpoint;

    public PluginCredentialRequest(String scope, IDaaSClientConfig config) {
        this.scope = scope;
        this.userAgentComponents = UserAgentContext.currentComponents();
        this.httpConfiguration = HttpConfiguration.copy(config.getHttpConfiguration());
        this.clientId = config.getClientId();
        this.idaasInstanceId = config.getIdaasInstanceId();
        this.developerApiEndpoint = config.getDeveloperApiEndpoint();
        this.openApiEndpoint = config.getOpenApiEndpoint();
    }

    public HttpConfiguration getHttpConfiguration() {
        return httpConfiguration == null ? new HttpConfiguration() : HttpConfiguration.copy(httpConfiguration);
    }

    public List<String> getUserAgentComponents() { return userAgentComponents; }
    public String getScope() { return scope; }
    public String getClientId() { return clientId; }
    public String getIdaasInstanceId() { return idaasInstanceId; }
    public String getDeveloperApiEndpoint() { return developerApiEndpoint; }
    /** Returns the configured OpenAPI endpoint, or null if omitted. Plugins that use it must validate it. */
    public String getOpenApiEndpoint() { return openApiEndpoint; }
}

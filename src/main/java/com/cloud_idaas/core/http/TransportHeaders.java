package com.cloud_idaas.core.http;

import com.cloud_idaas.core.config.UserAgentConfig;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.domain.constants.HttpConstants;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class TransportHeaders {
    private TransportHeaders() {}

    /** Fixed SDK diagnostics that never include a caller-supplied header name or value. */
    static final class InvalidUserAgent extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        private InvalidUserAgent(String message) { super(message); }
    }

    static Map<String, List<String>> withUserAgent(HttpRequest request, HttpConfiguration settings) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        String override = null;
        if (request.getHeaders() != null) {
            for (Map.Entry<String, List<String>> entry : request.getHeaders().entrySet()) {
                if (HttpConstants.USER_AGENT.equalsIgnoreCase(entry.getKey())) {
                    if (override != null || entry.getValue() == null || entry.getValue().size() != 1) {
                        throw new InvalidUserAgent("Expected exactly one User-Agent header");
                    }
                    override = entry.getValue().get(0);
                    try {
                        UserAgentConfig.validateHeaderValue(override);
                    } catch (IllegalArgumentException invalid) {
                        throw new InvalidUserAgent("Invalid User-Agent header value");
                    }
                } else {
                    result.put(entry.getKey(), entry.getValue());
                }
            }
        }
        result.put(HttpConstants.USER_AGENT, Collections.singletonList(override == null
                ? UserAgentConfig.compose(settings, null, UserAgentContext.currentComponents()) : override));
        return result;
    }
}

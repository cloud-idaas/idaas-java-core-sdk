package com.cloud_idaas.core.http;

import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.ServerException;
import com.cloud_idaas.core.exception.HttpException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

final class HttpErrors {
    private HttpErrors() {}

    static String requestId(java.util.Map<String, String> headers) {
        String fallback = null;
        if (headers != null) {
            for (java.util.Map.Entry<String, String> header : headers.entrySet()) {
                if ("x-acs-request-id".equalsIgnoreCase(header.getKey())) {
                    return header.getValue();
                }
                if ("x-request-id".equalsIgnoreCase(header.getKey())) fallback = header.getValue();
            }
        }
        return fallback;
    }

    static RuntimeException from(int status, String body, String requestId) {
        JsonObject fields = new JsonObject();
        if (body != null) {
            try {
                JsonElement parsed = JsonParser.parseString(body);
                if (parsed.isJsonObject()) fields = parsed.getAsJsonObject();
            } catch (com.google.gson.JsonParseException ignored) {
                // Status remains authoritative for an empty or non-JSON error.
            }
        }
        String code = safeIdentifier(field(fields, "error", "Code", null), String.valueOf(status));
        String message = "HTTP request failed with status " + status;
        String id = safeIdentifier(field(fields, "request_id", "RequestId", null), safeIdentifier(requestId, null));
        return status < 500 ? new ClientException(status, code, message, id)
                : new ServerException(status, code, message, id);
    }

    // Created only by the built-in request builder with fixed messages; no URL, header or body values.
    static final class InvalidRequest extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        InvalidRequest(String message) { super(message); }
    }

    static RuntimeException fromTransport(RuntimeException failure, boolean redact) {
        if (failure instanceof InvalidRequest) return new InvalidRequest(failure.getMessage());
        if (failure instanceof ClientException) {
            ClientException error = (ClientException) failure;
            return new ClientException(error.getStatusCode(), errorCode(error.getStatusCode(), error.getErrorCode(), redact),
                    "HTTP client request failed", safeIdentifier(error.getRequestId(), null));
        }
        if (failure instanceof ServerException) {
            ServerException error = (ServerException) failure;
            return new ServerException(error.getStatusCode(), errorCode(error.getStatusCode(), error.getErrorCode(), redact),
                    "HTTP server request failed", safeIdentifier(error.getRequestId(), null));
        }
        if (failure instanceof ClassifiedHttpException) return new ClassifiedHttpException(failure.getMessage());
        return classifiedFailure("HTTP transport failed", failure);
    }

    // Only known diagnostic categories cross the transport boundary. Provider messages, causes,
    // suppressed exceptions and custom class names can all contain request or configuration data.
    private static final java.util.List<Class<? extends Throwable>> DIAGNOSTIC_TYPES = java.util.Arrays.asList(
            java.net.UnknownHostException.class, javax.net.ssl.SSLHandshakeException.class,
            javax.net.ssl.SSLPeerUnverifiedException.class, javax.net.ssl.SSLException.class,
            java.net.ConnectException.class, java.net.SocketException.class, java.io.EOFException.class,
            java.security.NoSuchAlgorithmException.class, java.security.KeyStoreException.class,
            java.security.KeyManagementException.class, SecurityException.class,
            IllegalArgumentException.class, IllegalStateException.class);

    private static final class ClassifiedHttpException extends HttpException {
        private static final long serialVersionUID = 1L;

        private ClassifiedHttpException(String description) {
            super(description);
        }
    }

    static HttpException classifiedFailure(String operation, Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; depth < 8 && current != null; depth++) {
            for (Class<? extends Throwable> type : DIAGNOSTIC_TYPES) {
                if (type.isInstance(current)) {
                    return new ClassifiedHttpException(operation + " (" + type.getSimpleName() + ")");
                }
            }
            try {
                current = current.getCause();
            } catch (RuntimeException unreadableCause) {
                // Third-party throwables can override getCause().
                break;
            }
        }
        return new HttpException(operation);
    }

    private static String errorCode(int status, String code, boolean redact) {
        if (!redact && ("Connect Timeout".equals(code) || "Read Timeout".equals(code) || "Request Timeout".equals(code))) return code;
        if (redact && status != 0) return String.valueOf(status);
        if (redact && (code == null || !code.matches("[1-5][0-9]{2}"))) return null;
        return safeIdentifier(code, status == 0 ? null : String.valueOf(status));
    }

    private static String safeIdentifier(String value, String fallback) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}") ? value : fallback;
    }

    private static String field(JsonObject fields, String oauth, String api, String fallback) {
        JsonElement value = fields.has(oauth) ? fields.get(oauth) : fields.get(api);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return fallback;
        String text = value.getAsString();
        return text.isEmpty() ? fallback : text;
    }
}

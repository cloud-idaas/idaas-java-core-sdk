package com.cloud_idaas.core.util;

import com.cloud_idaas.core.exception.CredentialException;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Parses required string fields in nested credential responses for plugin and adapter authors.
 * The Akless adapters use this API for PAM responses. Parse failures omit response contents.
 */
public final class CredentialJsonFields {
    private static final TypeAdapter<JsonElement> JSON = new Gson().getAdapter(JsonElement.class);

    private CredentialJsonFields() {}

    public static Map<String, String> requireStrings(String body, String envelope, String object, String... fields) {
        JsonObject container = readEnvelope(body, envelope);
        return requiredFields(container, object, fields);
    }

    /** Parsed vendor fields and the earlier of the PAM envelope and vendor expiration times. */
    public static final class PamStsCredential {
        private final Map<String, String> fields;
        private final long expirationMillis;

        private PamStsCredential(Map<String, String> fields, long expirationMillis) {
            this.fields = fields;
            this.expirationMillis = expirationMillis;
        }

        public String get(String field) {
            return fields.get(field);
        }

        public long getExpirationMillis() {
            return expirationMillis;
        }
    }

    /** Reads one PAM STS response. The optional envelope expiration is in Unix seconds. */
    public static PamStsCredential readPamSts(String body, String vendorObject, String... fields) {
        JsonObject envelope = readEnvelope(body, "cloudAccountRoleAccessCredential");
        Map<String, String> values = requiredFields(envelope, vendorObject, fields);
        JsonElement expiration = envelope.getAsJsonObject(vendorObject).get("expiration");
        long vendorMillis = RequestUtil.getUTCDate(requireString(expiration)).getTime();
        JsonElement common = envelope.get("accessCredentialExpiresAt");
        if (common == null || common.isJsonNull()) return new PamStsCredential(values, vendorMillis);
        if (!common.isJsonPrimitive() || !common.getAsJsonPrimitive().isNumber()) throw invalidResponse();
        try {
            long seconds = common.getAsBigDecimal().longValueExact();
            Instant effective = Instant.ofEpochSecond(seconds);
            Instant vendor = Instant.ofEpochMilli(vendorMillis);
            return new PamStsCredential(values, effective.isBefore(vendor) ? effective.toEpochMilli() : vendorMillis);
        } catch (ArithmeticException | NumberFormatException | DateTimeException invalid) {
            throw invalidResponse();
        }
    }

    private static Map<String, String> requiredFields(JsonObject container, String object, String... fields) {
        if (object == null || fields == null) throw invalidResponse();
        JsonElement nested = container.get(object);
        if (nested == null || !nested.isJsonObject()) throw invalidResponse();
        Map<String, String> result = new HashMap<>();
        for (String field : fields) {
            if (field == null) throw invalidResponse();
            result.put(field, requireString(nested.getAsJsonObject().get(field)));
        }
        return result;
    }

    private static String requireString(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || StringUtil.isBlank(value.getAsString())) throw invalidResponse();
        return value.getAsString();
    }

    private static JsonObject readEnvelope(String body, String envelope) {
        try (JsonReader reader = new JsonReader(new StringReader(body))) {
            JsonObject root = JSON.read(reader).getAsJsonObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw invalidResponse();
            return root.get(envelope).getAsJsonObject();
        } catch (CredentialException invalid) {
            throw invalid;
        } catch (RuntimeException | IOException invalid) {
            // Parser messages and even member names may contain credential material.
            throw invalidResponse();
        }
    }

    private static CredentialException invalidResponse() {
        return new CredentialException("InvalidCredentialResponse", "Invalid credential response fields.");
    }
}

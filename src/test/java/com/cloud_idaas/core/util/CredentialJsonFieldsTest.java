package com.cloud_idaas.core.util;

import com.cloud_idaas.core.exception.CredentialException;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CredentialJsonFieldsTest {
    private static CredentialJsonFields.PamStsCredential parseSts(String envelopeFields) {
        String body = "{\"cloudAccountRoleAccessCredential\":{" + envelopeFields
                + "\"awsStsToken\":{\"expiration\":\"1970-01-01T00:00:10.500Z\",\"key\":\" sample \"}}}";
        return CredentialJsonFields.readPamSts(body, "awsStsToken", "key");
    }

    @Test void publicDeadlineMayShortenButNeverExtendVendorDeadline() {
        assertEquals(" sample ", parseSts("").get("key"));
        assertEquals(10500, parseSts("").getExpirationMillis());
        assertEquals(10500, parseSts("\"accessCredentialExpiresAt\":null,").getExpirationMillis());
        assertEquals(10500, parseSts("\"accessCredentialExpiresAt\":11,").getExpirationMillis());
        assertEquals(10000, parseSts("\"accessCredentialExpiresAt\":10,").getExpirationMillis());
        assertEquals(0, parseSts("\"accessCredentialExpiresAt\":0,").getExpirationMillis());
    }

    @Test void rejectsMalformedPublicDeadlineWithoutCredentialDetails() {
        for (String value : Arrays.asList("true", "{}", "[]", "1.25", "1e100", "\"private-marker\"")) {
            CredentialException error = assertThrows(CredentialException.class,
                    () -> parseSts("\"accessCredentialExpiresAt\":" + value + ","));
            assertEquals("InvalidCredentialResponse", error.getErrorCode());
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private-marker"));
        }
    }

    @Test void readsOnlyRequestedStringsWithoutNormalizingSecrets() {
        Map<String, String> fields = CredentialJsonFields.requireStrings(
                "{\"data\":{\"credentials\":{\"value\":\" abc \",\"ignored\":4}}}", "data", "credentials", "value");
        assertEquals(1, fields.size());
        assertEquals(" abc ", fields.get("value"));
    }

    @Test void rejectsMalformedOrIncorrectlyTypedDocumentsWithASafeError() {
        for (String body : Arrays.asList(null, "private-marker", "{data:{credentials:{value:'private-marker'}}}",
                "{\"data\":{\"credentials\":{\"value\":true}}}", "{\"data\":{\"credentials\":{\"value\":\"  \"}}}",
                "{}", "{\"data\":[]}", "{\"data\":{\"credentials\":null}}",
                "{\"data\":{\"credentials\":{\"value\":\"private-marker\"}}}{}")) {
            CredentialException error = assertThrows(CredentialException.class,
                    () -> CredentialJsonFields.requireStrings(body, "data", "credentials", "value"));
            assertEquals("InvalidCredentialResponse", error.getErrorCode());
            assertFalse(error.getMessage().contains("private-marker"));
            assertNull(error.getCause());
        }
    }
}

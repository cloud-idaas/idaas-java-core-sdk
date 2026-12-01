package com.cloud_idaas.core.implementation.authentication.pkcs7;

import com.cloud_idaas.core.cache.StaleValueBehavior;
import com.cloud_idaas.core.exception.CacheException;
import com.cloud_idaas.core.http.HttpClient;
import com.cloud_idaas.core.http.HttpMethod;
import com.cloud_idaas.core.http.HttpResponse;
import com.cloud_idaas.core.provider.Pkcs7AttestedDocumentProvider;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MetadataDocumentCacheTest {
    @Test
    void ec2HonorsItsLocalDeadlineDuringAnOutage() {
        assertLocalDeadline(true);
    }

    @Test
    void ecsHonorsItsLocalDeadlineDuringAnOutage() {
        assertLocalDeadline(false);
    }

    private void assertLocalDeadline(boolean aws) {
        Instant start = Instant.parse("2026-11-29T00:00:00Z");
        long lifetime = aws ? 2 : 1201;
        AtomicReference<Instant> now = new AtomicReference<>(start);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        AtomicBoolean offline = new AtomicBoolean();
        HttpClient http = request -> {
            if (offline.get()) throw new IllegalStateException("metadata unavailable");
            if (request.getMethod() == HttpMethod.PUT) return new HttpResponse(200, "session");
            // ECS signs the requested timestamp; AWS local reuse starts on document receipt.
            now.set(start.plusSeconds(1));
            return new HttpResponse(200, "ZG9jdW1lbnQ=");
        };
        Pkcs7AttestedDocumentProvider provider = aws
                ? AwsEc2Pkcs7AttestedDocumentProvider.builder().clock(clock).httpClient(http)
                        .tokenTtlSeconds(lifetime).staleValueBehavior(StaleValueBehavior.ALLOW).build()
                : AlibabaCloudEcsAttestedDocumentProvider.builder().clock(clock).httpClient(http)
                        .idaasInstanceId("fixture").defaultDocumentEffectiveSeconds(lifetime)
                        .staleValueBehavior(StaleValueBehavior.ALLOW).build();
        assertEquals("ZG9jdW1lbnQ=", provider.getAttestedDocument());
        offline.set(true);
        Instant deadline = (aws ? now.get() : start).plusSeconds(lifetime);
        now.set(deadline.minusNanos(1));
        assertEquals("ZG9jdW1lbnQ=", provider.getAttestedDocument());
        now.set(deadline);
        assertThrows(CacheException.class, provider::getAttestedDocument);
    }

    @Test
    void ecsReadsTrimmedPemAndCompactOrLineWrappedBase64() {
        String pem = "-----BEGIN PKCS7-----\r\nYQ==\r\n-----END PKCS7-----";
        AtomicReference<String> body = new AtomicReference<>("  " + pem + "\r\n");
        AlibabaCloudEcsAttestedDocumentProvider provider = AlibabaCloudEcsAttestedDocumentProvider.builder()
                .idaasInstanceId("fixture").clock(Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC))
                .httpClient(request -> new HttpResponse(200, request.getMethod() == HttpMethod.PUT ? "session" : body.get()))
                .build();
        assertEquals(pem, provider.refreshCredential().getValue());
        body.set("  ZG9j\r\ndW1lbnQ= \n");
        assertEquals("ZG9jdW1lbnQ=", provider.refreshCredential().getValue());
        body.set("ZG9jdW1lbnQ=");
        assertEquals("ZG9jdW1lbnQ=", provider.refreshCredential().getValue());
    }
}

package com.cloud_idaas.core.http;

import com.cloud_idaas.core.cache.strategy.NonBlockingPrefetchStrategy;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.UserAgentContext;
import com.cloud_idaas.core.credential.IDaaSCredential;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.HttpException;
import com.cloud_idaas.core.exception.ServerException;
import com.cloud_idaas.core.implementation.IDaaSMachineCredentialProvider;
import com.cloud_idaas.core.implementation.authentication.pkcs7.AlibabaCloudEcsAttestedDocumentProvider;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ProviderTransportContractTest {
    private static final String MARKER = "sensitive_fixture_25";

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2000-01-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }

    @Test void independentProviderSharesClockAcrossSlowResponseValidationAndCache() {
        MutableClock clock = new MutableClock();
        long started = clock.instant().getEpochSecond();
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> ua = new AtomicReference<>();
        HttpConfiguration settings = new HttpConfiguration();
        settings.setUserAgentHostnameEnabled(false);
        settings.setUserAgentApplicationName("tenant-a");
        settings.setHttpClient(request -> {
            calls.incrementAndGet();
            ua.set(request.getHeaders().get("User-Agent").get(0));
            clock.now = clock.now.plusSeconds(5);
            return new HttpResponse(200,"{\"access_token\":\"token\",\"token_type\":\"Bearer\",\"expires_in\":60}");
        });
        IDaaSMachineCredentialProvider provider = IDaaSMachineCredentialProvider.builder()
                .clientId("client").scope("api|read").tokenEndpoint("https://token.invalid")
                .authnMethod(TokenAuthnMethod.CLIENT_SECRET_POST).clientSecretSupplier(() -> "local")
                .httpClient(HttpClientFactory.createClient(settings)).clock(clock).build();
        IDaaSCredential first = UserAgentContext.withComponents(Arrays.asList("pam/2","adapter/1","pam/2"), provider::getCredential);
        assertEquals(started + 60, first.getExpiresAt());
        assertTrue(ua.get().contains(" pam/2 adapter/1 Java/"));
        assertTrue(ua.get().contains(" app/tenant-a"));
        assertSame(first, UserAgentContext.withComponents(Collections.singletonList("other/2"), provider::getCredential));
        assertEquals(1, calls.get());
        clock.now = Instant.ofEpochSecond(first.getExpiresAt());
        UserAgentContext.withComponents(Collections.singletonList("other/2"), provider::getCredential);
        assertEquals(2, calls.get());
        assertTrue(ua.get().contains(" other/2 "));
        assertFalse(ua.get().contains(" pam/2"));
        assertTrue(UserAgentContext.currentComponents().isEmpty());
    }

    @Test void sourceClockControlsEcsSigningAndBothMetadataRequests() {
        MutableClock clock = new MutableClock();
        AtomicInteger calls = new AtomicInteger();
        AlibabaCloudEcsAttestedDocumentProvider ecs = AlibabaCloudEcsAttestedDocumentProvider.builder()
                .idaasInstanceId("inst").clock(clock).httpClient(request -> {
                    int call = calls.incrementAndGet();
                    assertTrue(request.isRedactErrorBody());
                    if (call % 2 == 1) return new HttpResponse(200," \tsession\r\n");
                    assertEquals(Collections.singletonList("session"), request.getHeaders()
                            .get(com.cloud_idaas.core.domain.constants.HttpConstants.X_ALIYUN_ECS_METADATA_TOKEN));
                    assertTrue(request.getUrl().contains(String.valueOf(clock.instant().getEpochSecond())));
                    return new HttpResponse(200,"signed");
                }).build();
        assertEquals("signed", ecs.getAttestedDocument());
        assertEquals(clock.instant().getEpochSecond(), ecs.getSigningTime());
        assertEquals("signed", ecs.getAttestedDocument());
        assertEquals(2, calls.get());
        clock.now = clock.now.plusSeconds(3601);
        assertEquals("signed", ecs.getAttestedDocument());
        assertEquals(4, calls.get());
    }

    @Test void asyncPrefetchCapturesAndRestoresRequestSources() throws Exception {
        NonBlockingPrefetchStrategy strategy = new NonBlockingPrefetchStrategy();
        CompletableFuture<List<String>> sources = new CompletableFuture<>();
        UserAgentContext.withComponents(Collections.singletonList("outer/1"), () ->
                UserAgentContext.withComponents(Arrays.asList("inner/1", "outer/1"), () -> {
                    strategy.prefetch(() -> sources.complete(UserAgentContext.currentComponents()));
                    return null;
                }));
        assertEquals(Arrays.asList("outer/1","inner/1"), sources.get(3, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class, () -> UserAgentContext.withComponents(
                Collections.singletonList("failing/1"), () -> { throw new IllegalStateException(); }));
        assertTrue(UserAgentContext.currentComponents().isEmpty());
    }

    @Test void pluginRequestCarriesItsImmutableSourcesAndConfigurationAcrossThreads() throws Exception {
        com.cloud_idaas.core.config.IDaaSClientConfig owner = new com.cloud_idaas.core.config.IDaaSClientConfig();
        owner.getHttpConfiguration().setUserAgentApplicationName("original");
        com.cloud_idaas.core.provider.PluginCredentialRequest request = UserAgentContext.withComponents(
                Collections.singletonList("adapter/3"), () -> new com.cloud_idaas.core.provider.PluginCredentialRequest("api|read", owner));
        owner.getHttpConfiguration().setUserAgentApplicationName("changed");
        request.getHttpConfiguration().setUserAgentApplicationName("changed-again");
        String ua = CompletableFuture.supplyAsync(() -> com.cloud_idaas.core.config.UserAgentConfig.compose(
                request.getHttpConfiguration(), "Official/3", request.getUserAgentComponents())).get(3, TimeUnit.SECONDS);
        assertTrue(ua.startsWith("Official/3 idaas-java-core-sdk/"));
        assertTrue(ua.contains(" adapter/3 "));
        assertTrue(ua.endsWith(" app/original"));
        assertThrows(UnsupportedOperationException.class, () -> request.getUserAgentComponents().add("late/1"));
        assertEquals("adapter/unknown", com.cloud_idaas.core.config.UserAgentConfig.component(
                getClass(), "/not-present-here.properties", "adapter"));
    }

    @Test void overridesAndRetriesLeaveTheInputRequestUnchanged() {
        AtomicReference<List<String>> userAgent = new AtomicReference<>();
        HttpConfiguration config = new HttpConfiguration();
        config.setUserAgentOverride("explicit-whole-value");
        config.setHttpClient(request -> {
            userAgent.set(request.getHeaders().get("User-Agent"));
            return new HttpResponse(200,"ok");
        });
        HttpClient client = HttpClientFactory.createClient(config);
        HttpRequest request = new HttpRequest();
        UserAgentContext.withComponents(Collections.singletonList("first/1"), () -> client.send(request));
        client.send(request);
        assertNull(request.getHeaders());
        assertEquals(Collections.singletonList("explicit-whole-value"), userAgent.get());
        request.setHeaders(Collections.singletonMap("user-agent", Collections.singletonList("request-override")));
        client.send(request);
        assertEquals(Collections.singletonList("request-override"), userAgent.get());
    }

    @Test void ioFailuresDoNotRetainSensitiveMessagesCausesOrSuppressedExceptions() throws Exception {
        for (IOException failure : Arrays.asList(new IOException(MARKER),
                new SocketTimeoutException("connect timed out " + MARKER),
                new SocketTimeoutException("read timed out " + MARKER), new SocketTimeoutException("超时"),
                new java.net.UnknownHostException(MARKER), new javax.net.ssl.SSLHandshakeException(MARKER))) {
            DefaultOKHttpClientImp transport = DefaultOKHttpClientImp.builder().build();
            Field underlying = DefaultOKHttpClientImp.class.getDeclaredField("okHttpClient");
            underlying.setAccessible(true);
            underlying.set(transport, new OkHttpClient.Builder().addInterceptor(chain -> {throw failure;}).build());
            RuntimeException safe = assertThrows(RuntimeException.class, () -> transport.send(
                    new HttpRequest.Builder().url("https://offline.invalid").httpMethod(HttpMethod.GET).build()));
            if (!(failure instanceof SocketTimeoutException)) assertTrue(safe instanceof HttpException);
            else if (failure.getMessage().startsWith("connect")) assertTrue(safe instanceof ClientException);
            else assertTrue(safe instanceof ServerException);
            if ("超时".equals(failure.getMessage())) assertEquals("Request Timeout", ((ServerException) safe).getErrorCode());
            if (failure instanceof java.net.UnknownHostException || failure instanceof javax.net.ssl.SSLHandshakeException) {
                assertTrue(safe.getMessage().contains(failure.getClass().getSimpleName()));
                RuntimeException rewrapped = HttpErrors.fromTransport(safe, true);
                assertEquals(safe.getMessage(), rewrapped.getMessage());
                assertNull(rewrapped.getCause());
            }
            assertFalse(safe.toString().contains(MARKER));
            assertNull(safe.getCause());
            assertEquals(0,safe.getSuppressed().length);
        }
    }

    @Test void connectionStageClassifiesLocalizedSocketTimeout() throws Exception {
        DefaultOKHttpClientImp transport = DefaultOKHttpClientImp.builder().build();
        Field field = DefaultOKHttpClientImp.class.getDeclaredField("okHttpClient");
        field.setAccessible(true);
        OkHttpClient original = (OkHttpClient) field.get(transport);
        javax.net.SocketFactory sockets = org.mockito.Mockito.mock(javax.net.SocketFactory.class);
        org.mockito.Mockito.when(sockets.createSocket()).thenReturn(new java.net.Socket() {
            @Override public void connect(java.net.SocketAddress endpoint, int timeout) throws IOException {
                throw new SocketTimeoutException("fixture 超时");
            }
        });
        field.set(transport, original.newBuilder().proxy(java.net.Proxy.NO_PROXY)
                .socketFactory(sockets).retryOnConnectionFailure(false).build());
        HttpRequest request = new HttpRequest.Builder().url("http://127.0.0.1").httpMethod(HttpMethod.GET).build();
        ClientException error = assertThrows(ClientException.class, () -> transport.send(request));
        assertEquals("Connect Timeout", error.getErrorCode());
        assertNull(error.getCause());
    }

    @Test void incompleteSuccessfulBodyReportsReadStageOrTruncationWithoutBodyDetails() throws Exception {
        for (IOException failure : Arrays.asList(new java.io.EOFException(MARKER), new SocketTimeoutException("connect " + MARKER))) {
            DefaultOKHttpClientImp transport = DefaultOKHttpClientImp.builder().build();
            Field field = DefaultOKHttpClientImp.class.getDeclaredField("okHttpClient");
            field.setAccessible(true);
            OkHttpClient original = (OkHttpClient) field.get(transport);
            okhttp3.ResponseBody body = new okhttp3.ResponseBody() {
                private final okio.BufferedSource input = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer()) {
                    @Override public long read(okio.Buffer sink, long byteCount) throws IOException { throw failure; }
                });
                @Override public okhttp3.MediaType contentType() { return null; }
                @Override public long contentLength() { return -1; }
                @Override public okio.BufferedSource source() { return input; }
            };
            field.set(transport, original.newBuilder().addInterceptor(chain -> new okhttp3.Response.Builder()
                    .request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body).build()).build());
            HttpRequest request = new HttpRequest.Builder().url("https://offline.invalid").httpMethod(HttpMethod.GET).build();
            RuntimeException error = assertThrows(RuntimeException.class, () -> transport.send(request));
            if (failure instanceof SocketTimeoutException) assertEquals("Read Timeout", ((ServerException) error).getErrorCode());
            else assertTrue(error.getMessage().startsWith("Incomplete HTTP response"));
            assertFalse(error.getMessage().contains(MARKER));
            assertNull(error.getCause());
        }
    }

    @Test void wrappedNetworkFailuresPreserveOnlyTheKnownCauseCategory() throws Exception {
        for (IOException nested : Arrays.asList(new javax.net.ssl.SSLHandshakeException(MARKER),
                new java.net.UnknownHostException(MARKER), new javax.net.ssl.SSLPeerUnverifiedException(MARKER))) {
            DefaultOKHttpClientImp transport = DefaultOKHttpClientImp.builder().build();
            Field client = DefaultOKHttpClientImp.class.getDeclaredField("okHttpClient");
            client.setAccessible(true);
            client.set(transport, new OkHttpClient.Builder().addInterceptor(chain -> {
                throw new IOException(MARKER, nested);
            }).build());
            HttpException safe = assertThrows(HttpException.class, () -> transport.send(
                    new HttpRequest.Builder().url("https://offline.invalid").httpMethod(HttpMethod.GET).build()));
            assertTrue(safe.getMessage().contains(nested.getClass().getSimpleName()));
            assertFalse(safe.toString().contains(MARKER));
            assertNull(safe.getCause());
        }
        IOException first = new IOException(MARKER);
        first.initCause(new IOException(MARKER, first));
        assertEquals("failed", HttpErrors.classifiedFailure("failed", first).getMessage());
    }

    @Test void malformedRequestsIdentifyTheFieldWithoutIncludingItsValue() {
        HttpClient transport = DefaultOKHttpClientImp.builder().build();
        HttpRequest request = new HttpRequest.Builder().url("invalid-" + MARKER).httpMethod(HttpMethod.GET).build();
        IllegalArgumentException badUrl = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        assertEquals("Invalid HTTP request URL", badUrl.getMessage());
        assertNull(badUrl.getCause());
        request.setUrl("https://offline.invalid");
        request.setHeaders(Collections.singletonMap("Authorization", Collections.singletonList(MARKER + "\r\n")));
        IllegalArgumentException badHeader = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        assertEquals("Invalid HTTP request headers", badHeader.getMessage());
        assertNull(badHeader.getCause());
    }

    @Test void invalidUserAgentRetainsItsSpecificSafeDiagnostic() {
        HttpClient transport = DefaultOKHttpClientImp.builder().build();
        HttpRequest request = new HttpRequest.Builder().url("https://offline.invalid").httpMethod(HttpMethod.GET).build();
        request.setHeaders(Collections.singletonMap("User-Agent", Collections.singletonList(MARKER + "\r\n")));
        IllegalArgumentException invalid = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        assertEquals("Invalid User-Agent header value", invalid.getMessage());
        assertNull(invalid.getCause());
        java.util.Map<String,List<String>> duplicate = new java.util.LinkedHashMap<>();
        duplicate.put("User-Agent", Collections.singletonList(MARKER));
        duplicate.put("user-agent", Collections.singletonList("other"));
        request.setHeaders(duplicate);
        IllegalArgumentException repeated = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        assertEquals("Expected exactly one User-Agent header", repeated.getMessage());
        assertNull(repeated.getCause());
    }

    @Test void borrowedNativeTransportRetainsSafeSdkValidationErrors() {
        HttpClient raw = HttpClientFactory.forProvider(DefaultOKHttpClientImp.builder().build());
        HttpRequest request = new HttpRequest.Builder().url("private-" + MARKER).httpMethod(HttpMethod.GET).build();
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> raw.send(request));
        assertEquals("Invalid HTTP request URL", failure.getMessage());
        assertNull(failure.getCause());
    }

    @Test void gatewayRequestIdHasPrecedenceRegardlessOfHeaderOrderOrCase() {
        for (boolean genericFirst : new boolean[]{true, false}) {
            java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
            if (genericFirst) headers.put("X-Request-Id", "generic-id");
            headers.put("X-Acs-Request-Id", "gateway-id");
            headers.put("X-Request-Id", "generic-id");
            HttpResponse response = new HttpResponse(403, "{}");
            response.setHeaders(headers);
            HttpClient client = HttpClientFactory.forProvider(request -> response);
            assertEquals("gateway-id", assertThrows(ClientException.class, () -> client.send(new HttpRequest())).getRequestId());
        }
    }

    @Test void thirdPartyTransportErrorsExposeOnlyKnownCategories() {
        HttpClient client = HttpClientFactory.forProvider(request -> { throw new IllegalStateException(MARKER); });
        HttpException failure = assertThrows(HttpException.class, () -> client.send(new HttpRequest()));
        assertTrue(failure.getMessage().contains("IllegalStateException"));
        assertFalse(failure.toString().contains(MARKER));
        assertNull(failure.getCause());
    }

    @Test void customTransportDoesNotRetainExceptionBodyOrCarrierCause() {
        HttpConfiguration config = new HttpConfiguration();
        config.setHttpClient(req -> {throw new ClientException("invalid_client", MARKER, "trace-1", new IOException(MARKER));});
        ClientException safe = assertThrows(ClientException.class, () -> HttpClientFactory.createClient(config).send(new HttpRequest()));
        assertEquals("invalid_client", safe.getErrorCode());
        assertEquals("trace-1", safe.getRequestId());
        assertFalse(safe.getMessage().contains(MARKER));
        assertNull(safe.getCause());
        config.setHttpClient(req -> new HttpResponse(503, "{\"error_description\":\"" + MARKER + "\"}"));
        ServerException classified = assertThrows(ServerException.class, () -> HttpClientFactory.createClient(config).send(new HttpRequest()));
        assertEquals(503,classified.getStatusCode());
        assertFalse(classified.getMessage().contains(MARKER));
    }
}

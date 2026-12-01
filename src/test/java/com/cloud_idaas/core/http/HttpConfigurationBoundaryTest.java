package com.cloud_idaas.core.http;

import com.cloud_idaas.core.cache.StaleValueBehavior;
import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.IDaaSClientConfig;
import com.cloud_idaas.core.config.IdentityAuthenticationConfiguration;
import com.cloud_idaas.core.exception.ConfigException;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.util.JSONUtil;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import okhttp3.OkHttpClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.X509TrustManager;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HttpConfigurationBoundaryTest {
    @AfterEach void reset() { IDaaSCredentialProviderFactory.reset(); }

    private static IDaaSClientConfig config(HttpConfiguration http) {
        IDaaSClientConfig config = new IDaaSClientConfig();
        config.setClientId("client");
        config.setIdaasInstanceId("id");
        config.setScope("test|read");
        config.setIssuer("https://example.invalid");
        config.setTokenEndpoint("https://example.invalid/token");
        IdentityAuthenticationConfiguration auth = new IdentityAuthenticationConfiguration();
        auth.setAuthnMethod(TokenAuthnMethod.CLIENT_SECRET_POST);
        auth.setClientSecretEnvVarName("OFFLINE_TEST");
        config.setAuthnConfiguration(auth);
        config.setHttpConfiguration(http);
        return config;
    }

    @Test void allInitializationEntrypointsReportTheSameSafeDiagnostic(@TempDir Path tmp) throws Exception {
        String[] fields = {"userAgentHostname","userAgentApplicationName","userAgentApplicationVersion",
                "userAgentDeploymentEnvironment","userAgentOverride","unsafeIgnoreSSLCert"};
        for (String field : fields) {
            boolean tls = field.equals("unsafeIgnoreSSLCert");
            String value = tls ? "true" : "\"private-fixture\\nheader\"";
            HttpConfiguration http = JSONUtil.parseObject("{\"" + field + "\":" + value + "}", HttpConfiguration.class);
            http.setUserAgentHostnameEnabled(false);
            IDaaSClientConfig invalid = config(http);
            Path file = tmp.resolve("client.json");
            Files.write(file, JSONUtil.toJSONString(invalid).getBytes(StandardCharsets.UTF_8));
            String code = tls ? "UnsafeTlsConfiguration" : "InvalidUserAgent";
            for (Runnable operation : new Runnable[]{() -> IDaaSCredentialProviderFactory.configure(invalid),
                    () -> IDaaSCredentialProviderFactory.init(invalid), () -> IDaaSCredentialProviderFactory.init(file.toString())}) {
                IDaaSCredentialProviderFactory.reset();
                ConfigException failure = assertThrows(ConfigException.class, operation::run);
                assertEquals(code, failure.getErrorCode(),field);
                assertFalse(failure.getMessage().contains("private-fixture"));
                assertThrows(ConfigException.class, IDaaSCredentialProviderFactory::getStaleValueBehavior);
            }
        }
    }

    @Test void rawProviderInheritsCommittedDiagnosticsWhileExplicitClientRemainsIndependent() {
        IDaaSCredentialProviderFactory.reset();
        HttpConfiguration http = new HttpConfiguration();
        http.setUserAgentOverride("committed");
        IDaaSClientConfig settings = config(http);
        settings.setStaleValueBehavior(StaleValueBehavior.STRICT);
        IDaaSCredentialProviderFactory.configure(settings);
        settings.setStaleValueBehavior(StaleValueBehavior.LENIENT);
        assertEquals(StaleValueBehavior.STRICT, IDaaSCredentialProviderFactory.getStaleValueBehavior());
        AtomicReference<String> seen = new AtomicReference<>();
        HttpClient supplied = req -> {
            seen.set(req.getHeaders().get("User-Agent").get(0));
            return new HttpResponse(200,"ok");
        };
        HttpClient bound = HttpClientFactory.forProvider(supplied);
        http.setUserAgentOverride("changed-after-configure");
        bound.send(new HttpRequest());
        assertEquals("committed",seen.get());
        HttpConfiguration explicit = new HttpConfiguration();
        explicit.setHttpClient(supplied);
        explicit.setUserAgentOverride("independent");
        HttpClientFactory.forProvider(HttpClientFactory.createClient(explicit)).send(new HttpRequest());
        assertEquals("independent",seen.get());
        IDaaSCredentialProviderFactory.reset();
        IDaaSCredentialProviderFactory.configure(config(null));
        assertEquals(StaleValueBehavior.LENIENT,IDaaSCredentialProviderFactory.getStaleValueBehavior());
        bound.send(new HttpRequest());
        assertEquals("committed",seen.get());
    }

    @Test void rawClientBuiltBeforeConfigureBindsTheFirstCommittedDiagnosticsItUses() {
        IDaaSCredentialProviderFactory.reset();
        AtomicReference<String> header = new AtomicReference<>();
        HttpClient transport = HttpClientFactory.forProvider(request -> {
            header.set(request.getHeaders().get("User-Agent").get(0));
            return new HttpResponse(200, "ok");
        });
        transport.send(new HttpRequest());
        assertTrue(header.get().startsWith("idaas-java-core-sdk/"));
        HttpConfiguration first = new HttpConfiguration();
        first.setUserAgentOverride("first/1");
        IDaaSCredentialProviderFactory.configure(config(first));
        transport.send(new HttpRequest());
        assertEquals("first/1", header.get());
        IDaaSCredentialProviderFactory.reset();
        HttpConfiguration second = new HttpConfiguration();
        second.setUserAgentOverride("second/1");
        IDaaSCredentialProviderFactory.configure(config(second));
        transport.send(new HttpRequest());
        assertEquals("first/1", header.get());
    }

    @Test void beanBindingCannotAuthorizeTestOnlyTlsBypass() throws Exception {
        HttpConfiguration config = new HttpConfiguration();
        java.beans.PropertyDescriptor property =
                new java.beans.PropertyDescriptor("unsafeIgnoreSSLCert", HttpConfiguration.class);
        property.getWriteMethod().invoke(config, true);
        ConfigException blocked = assertThrows(ConfigException.class, () -> HttpClientFactory.createClient(config));
        assertEquals("UnsafeTlsConfiguration", blocked.getErrorCode());
        config.disableTlsVerificationForTesting();
        assertTrue(HttpConfiguration.copy(config).getUnsafeIgnoreSSLCert());
        property.getWriteMethod().invoke(config, false);
        assertFalse(HttpConfiguration.copy(config).getUnsafeIgnoreSSLCert());
        property.getWriteMethod().invoke(config, true);
        assertThrows(ConfigException.class, () -> HttpClientFactory.createClient(config));
    }

    @Test void nativeCallerTransportInheritsFactoryOverrideOnTheWire() throws Exception {
        HttpConfiguration settings = new HttpConfiguration();
        settings.setUserAgentOverride("from-factory");
        IDaaSCredentialProviderFactory.reset();
        IDaaSCredentialProviderFactory.configure(config(settings));
        AtomicReference<String> header = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/ua", exchange -> {
            header.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.sendResponseHeaders(204,-1);
            exchange.close();
        });
        server.start();
        try {
            HttpRequest request = new HttpRequest.Builder().httpMethod(HttpMethod.GET)
                    .url("http://127.0.0.1:" + server.getAddress().getPort() + "/ua").build();
            HttpClientFactory.forProvider(DefaultOKHttpClientImp.builder().build()).send(request);
            assertEquals("from-factory",header.get());
            HttpConfiguration independent = new HttpConfiguration();
            independent.setUserAgentOverride("from-independent-client");
            HttpClientFactory.forProvider(HttpClientFactory.createClient(independent)).send(request);
            assertEquals("from-independent-client",header.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void persistedRuntimeDependenciesRequireExplicitReinjection() throws Exception {
        HttpClient custom = req -> new HttpResponse(200,"ok");
        X509TrustManager trust = SSLSocketFactoryProvider.getX509TrustManager(false);
        for (boolean client : new boolean[]{true,false}) {
            HttpConfiguration http = new HttpConfiguration();
            if (client) http.setHttpClient(custom);
            else http.setTrustManager(trust);
            ByteArrayOutputStream serialized = new ByteArrayOutputStream();
            try (ObjectOutputStream output = new ObjectOutputStream(serialized)) { output.writeObject(http); }
            HttpConfiguration fromStream;
            try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(serialized.toByteArray()))) {
                fromStream = (HttpConfiguration)input.readObject();
            }
            HttpConfiguration fromJson = JSONUtil.parseObject(JSONUtil.toJSONString(http),HttpConfiguration.class);
            for (HttpConfiguration restored : new HttpConfiguration[]{fromJson,fromStream}) {
                ConfigException missing = assertThrows(ConfigException.class, () -> HttpClientFactory.createClient(restored));
                assertEquals("TransportReinjectionRequired",missing.getErrorCode());
                if (client) restored.setHttpClient(custom);
                else restored.setTrustManager(trust);
                assertNotNull(HttpClientFactory.createClient(restored));
            }
        }
    }

    @Test void changingTimeoutsSharesPoolAndDispatcherAndLeavesOriginalUsable() throws Exception {
        DefaultOKHttpClientImp original = (DefaultOKHttpClientImp)HttpClientFactory.createClient(new HttpConfiguration());
        assertSame(original,original.withTimeouts(5000,10000));
        DefaultOKHttpClientImp updated = original.withTimeouts(1234,321);
        assertTrue(updated.hasExplicitConfiguration());
        Field field = DefaultOKHttpClientImp.class.getDeclaredField("okHttpClient");
        field.setAccessible(true);
        OkHttpClient first = (OkHttpClient)field.get(original);
        OkHttpClient second = (OkHttpClient)field.get(updated);
        assertSame(first.connectionPool(),second.connectionPool());
        assertSame(first.dispatcher(),second.dispatcher());
        assertEquals(5000,first.connectTimeoutMillis());
        assertEquals(1234,second.connectTimeoutMillis());
        assertEquals(321,second.readTimeoutMillis());
    }
}

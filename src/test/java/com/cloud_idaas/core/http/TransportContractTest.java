package com.cloud_idaas.core.http;

import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.config.IDaaSClientConfig;
import com.cloud_idaas.core.config.IdentityAuthenticationConfiguration;
import com.cloud_idaas.core.config.UserAgentConfig;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.HttpException;
import com.cloud_idaas.core.exception.ServerException;
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.util.TokenAuthnMethod;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.*;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TransportContractTest {
    @AfterEach void reset() {
        IDaaSCredentialProviderFactory.reset();
    }

    private static void configure(HttpConfiguration transport) {
        IDaaSClientConfig config = new IDaaSClientConfig();
        config.setClientId("test");
        config.setIdaasInstanceId("instance");
        config.setScope("example|read");
        config.setIssuer("https://example.invalid");
        config.setTokenEndpoint("https://example.invalid/token");
        IdentityAuthenticationConfiguration auth = new IdentityAuthenticationConfiguration();
        auth.setAuthnMethod(TokenAuthnMethod.CLIENT_SECRET_POST);
        auth.setClientSecretEnvVarName("TEST_CLIENT_SECRET");
        config.setAuthnConfiguration(auth);
        config.setHttpConfiguration(transport);
        IDaaSCredentialProviderFactory.reset();
        IDaaSCredentialProviderFactory.configure(config);
    }

    private static HttpRequest get(String address) {
        return new HttpRequest.Builder().httpMethod(HttpMethod.GET).url(address).build();
    }

    @Test void injectedTransportHandlesWarmupMetadataAndTokenExchange() {
        String tokenType = "urn:ietf:params:oauth:token-type:access_token";
        List<HttpRequest> requests = new ArrayList<>();
        HttpConfiguration http = new HttpConfiguration();
        http.setUserAgentHostnameEnabled(false);
        http.setHttpClient(request -> {
            requests.add(request);
            if (request.getMethod() == HttpMethod.GET) {
                String claims = "{\"exp\":" + (System.currentTimeMillis() / 1000 + 3600) + "}";
                Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
                return new HttpResponse(200, encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8))
                        + "." + encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + ".");
            }
            return new HttpResponse(200, "{\"access_token\":\"demo\",\"token_type\":\"Bearer\",\"expires_in\":3600,"
                    + "\"issued_token_type\":\"" + tokenType + "\"}");
        });
        IDaaSClientConfig config = new IDaaSClientConfig();
        config.setIdaasInstanceId("demo-instance");
        config.setClientId("demo-client");
        config.setIssuer("https://example.invalid");
        config.setTokenEndpoint("https://example.invalid/token");
        config.setScope("demo|read");
        IdentityAuthenticationConfiguration auth = new IdentityAuthenticationConfiguration();
        auth.setAuthnMethod(TokenAuthnMethod.OIDC);
        auth.setClientDeployEnvironment(com.cloud_idaas.core.domain.constants.ClientDeployEnvironmentEnum.GOOGLE_VM);
        auth.setApplicationFederatedCredentialName("demo");
        config.setAuthnConfiguration(auth);
        config.setHttpConfiguration(http);
        IDaaSCredentialProviderFactory.reset();
        IDaaSCredentialProviderFactory.init(config);
        assertEquals("demo", IDaaSCredentialProviderFactory.getIDaaSCredentialProvider().getBearerToken());
        assertEquals("demo", IDaaSCredentialProviderFactory.getIDaaSTokenExchangeCredentialProvider()
                .getIssuedToken("subject", tokenType, tokenType));
        assertEquals(2, requests.stream().filter(r -> r.getMethod() == HttpMethod.POST).count());
        assertTrue(requests.stream().anyMatch(r -> r.getMethod() == HttpMethod.GET && r.getUrl().contains("metadata.google.internal")));
        for (HttpRequest request : requests) {
            assertEquals(1, request.getHeaders().get("User-Agent").size());
            assertFalse(request.getHeaders().get("User-Agent").get(0).contains("hostname/"));
        }
    }

    @Test void componentCompositionKeepsDistinctVersionsAndOfficialPrefix() {
        HttpConfiguration config = new HttpConfiguration();
        config.setUserAgentHostnameEnabled(false);
        config.setUserAgentHostname("suppressed");
        config.setUserAgentApplicationName("worker");
        config.setUserAgentApplicationVersion("2.1");
        config.setUserAgentDeploymentEnvironment("daily");
        String ua = UserAgentConfig.compose(config, "Official/2", Arrays.asList("plugin/1", "plugin/2", "plugin/1"));
        assertTrue(ua.startsWith("Official/2 idaas-java-core-sdk/"));
        assertTrue(ua.contains(" plugin/1 plugin/2 Java/"));
        assertFalse(ua.contains("hostname/"));
        assertTrue(ua.endsWith(" app/worker app-version/2.1 deployment/daily"));
        // The official UA is opaque, even when it contains text resembling a participating SDK.
        String augmented = UserAgentConfig.compose(config, "Official/2 plugin/1", Arrays.asList("plugin/1", "plugin/1", "plugin/10"));
        assertTrue(augmented.startsWith("Official/2 plugin/1 idaas-java-core-sdk/"));
        assertTrue(augmented.contains(" plugin/1 plugin/10 Java/"));
        assertThrows(IllegalArgumentException.class, () -> UserAgentConfig.compose(config, "x\r\ny", Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> UserAgentConfig.compose(config, null, Collections.singleton("Bad Repo")));
    }

    @Test void injectedTransportReceivesOneHeaderAndReportsStructuredErrors() {
        HttpConfiguration config = new HttpConfiguration();
        config.setUserAgentHostname("test-host");
        AtomicReference<HttpRequest> received = new AtomicReference<>();
        config.setHttpClient(request -> {
            received.set(request);
            return new HttpResponse(401, "{\"error\":\"invalid_client\",\"request_id\":\"request-test\"}");
        });
        configure(config);
        ClientException failure = assertThrows(ClientException.class, () ->
                OAuth2TokenUtil.getTokenWithClientSecretBasic("id", "test", "https://example.invalid/token", "example|read"));
        assertEquals("invalid_client", failure.getErrorCode());
        assertEquals(401, failure.getStatusCode());
        assertEquals("request-test", failure.getRequestId());
        assertTrue(received.get().getHeaders().get("User-Agent").get(0).contains("hostname/test-host"));
        Map<String, List<String>> headers = Collections.singletonMap("user-agent", Collections.singletonList("caller/1"));
        HttpRequest request = get("https://example.invalid/metadata");
        request.setHeaders(headers);
        assertThrows(ClientException.class, () -> HttpClientFactory.getDefaultHttpClient().send(request));
        assertEquals(Collections.singletonList("caller/1"), received.get().getHeaders().get("User-Agent"));
        assertSame(headers, request.getHeaders());
    }

    @Test void defaultTransportWritesOneHeaderAndHandlesNonstandardErrors() throws Exception {
        AtomicReference<List<String>> ua = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            ua.set(exchange.getRequestHeaders().get("User-Agent"));
            exchange.getResponseHeaders().set("x-acs-request-id", "header-id");
            byte[] body = "{\"Code\":[],\"Message\":{}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            HttpRequest request = get("http://127.0.0.1:" + server.getAddress().getPort());
            HttpClient client = DefaultOKHttpClientImp.builder().build();
            ServerException error = assertThrows(ServerException.class, () -> client.send(request));
            assertEquals("header-id", error.getRequestId());
            assertEquals(500, error.getStatusCode());
            assertEquals("500", error.getErrorCode());
            assertEquals(1, ua.get().size());
            assertTrue(ua.get().get(0).startsWith("idaas-java-core-sdk/"));
            request.setHeaders(Collections.singletonMap("User-Agent", Collections.singletonList("custom/2")));
            assertThrows(ServerException.class, () -> client.send(request));
            assertEquals(Collections.singletonList("custom/2"), ua.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void legacyJsonTlsFlagMustNotSilentlyDisableCertificateValidation() {
        HttpConfiguration fromFile = new com.google.gson.Gson().fromJson("{\"unsafeIgnoreSSLCert\":true}", HttpConfiguration.class);
        assertThrows(com.cloud_idaas.core.exception.ConfigException.class, () -> configure(fromFile));
    }

    @Test void tlsUsesSystemTrustByDefaultAndSupportsPrivateTrustOrTestOverride(@TempDir Path directory) throws Exception {
        Path keystore = directory.resolve("loopback.p12");
        String keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();
        Process generator = new ProcessBuilder(keytool, "-genkeypair", "-alias", "test", "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass", "test-only", "-keypass", "test-only",
                "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-ext", "SAN=IP:127.0.0.1",
                "-validity", "1").redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log").toFile()).start();
        assertTrue(generator.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, generator.exitValue());
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) { keys.load(in, "test-only".toCharArray()); }
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, "test-only".toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/", exchange -> { exchange.sendResponseHeaders(200, -1); exchange.close(); });
        server.start();
        try {
            HttpRequest request = get("https://127.0.0.1:" + server.getAddress().getPort() + "/");
            HttpConfiguration config = new HttpConfiguration();
            configure(config);
            assertThrows(HttpException.class, () -> HttpClientFactory.getDefaultHttpClient().send(request));
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(keys);
            config.setTrustManager((X509TrustManager) tmf.getTrustManagers()[0]);
            configure(config);
            assertEquals(200, HttpClientFactory.getDefaultHttpClient().send(request).getStatusCode());
            config.setTrustManager(null);
            config.disableTlsVerificationForTesting();
            configure(config);
            assertEquals(200, HttpClientFactory.getDefaultHttpClient().send(request).getStatusCode());
        } finally {
            server.stop(0);
        }
    }
}

package com.cloud_idaas.core.http;

import com.cloud_idaas.core.domain.DeviceCodeResponse;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.CredentialException;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DeviceAuthorizationContractTest {
    private static final String COMPLETE = "https://issuer.test/device?user_code=ABCD";
    private static final String BASE = "https://issuer.test/device";

    private DeviceCodeResponse read(String body) {
        HttpClient client = request -> new HttpResponse(200, body);
        return new OAuth2TokenClient(client, Clock.systemUTC()).getDeviceCode("client", "openid", BASE);
    }

    @Test
    void optionalScopeIsOmittedFromEncodedDeviceForm() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> form = new AtomicReference<>();
        server.createContext("/", exchange -> {
            boolean device = "/device".equals(exchange.getRequestURI().getPath());
            if (device) {
                try (Scanner input = new Scanner(exchange.getRequestBody(), "UTF-8").useDelimiter("\\A")) {
                    form.set(input.hasNext() ? input.next() : "");
                }
            }
            String json = device ? deviceBody(",\"interval\":1") : "{\"access_token\":\"ok\",\"token_type\":\"Bearer\",\"expires_in\":300}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            OAuth2TokenClient client = new OAuth2TokenClient(HttpClientFactory.createClient(
                    new com.cloud_idaas.core.config.HttpConfiguration()), Clock.systemUTC());
            assertEquals("ok", client.authorizeDevice("client", null, url + "/device", url + "/token", prompt -> {}).getAccessToken());
            assertEquals("client_id=client", form.get());
            for (String blank : Arrays.asList("", "  ")) {
                client.getDeviceCode("client", blank, url + "/device");
                assertEquals("client_id=client", form.get());
            }
            client.getDeviceCode("client", "openid", url + "/device");
            assertTrue(Arrays.asList(form.get().split("&")).contains("scope=openid"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void deviceFlowRejectsMissingClientIdBeforeTransportOrPrompt() {
        OAuth2TokenClient client = new OAuth2TokenClient(request -> {
            throw new AssertionError("Unexpected HTTP request");
        }, Clock.systemUTC());
        for (String id : Arrays.asList(null, "", "  ")) {
            assertThrows(IllegalArgumentException.class, () -> client.authorizeDevice(id, null, BASE, TOKEN,
                    prompt -> fail("Unexpected device prompt")));
            assertThrows(IllegalArgumentException.class, () -> client.getTokenByDeviceCode(id, "code", TOKEN));
        }
    }

    @Test
    void acceptsCompleteLinksAndManualVerificationWithAUserCode() {
        JsonObject json = new JsonObject();
        json.addProperty("device_code", "device-secret");
        json.addProperty("verification_uri_complete", COMPLETE);
        assertEquals(COMPLETE, read(json.toString()).getVerificationUriComplete());
        json.addProperty("user_code", "ABCD");
        json.addProperty("verification_uri", BASE);
        json.addProperty("expires_in", "600");
        json.addProperty("expires_at", "1900000600");
        json.addProperty("interval", "5");
        DeviceCodeResponse eiam = read(json.toString());
        assertEquals("device-secret", eiam.getDeviceCode());
        assertEquals(COMPLETE, eiam.getVerificationUriComplete());
        assertEquals(Long.valueOf(600), eiam.getExpiresIn());
        assertEquals(Long.valueOf(1900000600L), eiam.getExpiresAt());
        assertEquals(Long.valueOf(5), eiam.getInterval());
        json.remove("verification_uri_complete");
        DeviceCodeResponse manual = read(json.toString());
        assertEquals(BASE, manual.getVerificationUri());
        assertEquals("ABCD", manual.getUserCode());
        assertNull(manual.getVerificationUriComplete());
    }

    @Test
    void rejectsPlaintextVerificationLinksBeforePromptingOrPolling() {
        String http = "http://issuer.test/device?user_code=ABCD";
        for (String[] links : new String[][]{{http, null}, {null, http}, {http, COMPLETE}, {BASE, http},
                {"http://localhost/device", null}}) {
            JsonObject body = new JsonObject();
            body.addProperty("device_code", "device-secret");
            body.addProperty("user_code", "ABCD");
            if (links[0] != null) body.addProperty("verification_uri", links[0]);
            if (links[1] != null) body.addProperty("verification_uri_complete", links[1]);
            OAuth2TokenClient client = new OAuth2TokenClient(request -> {
                assertEquals(BASE, request.getUrl());
                return new HttpResponse(200, body.toString());
            }, Clock.systemUTC());
            CredentialException error = assertThrows(CredentialException.class, () -> client.authorizeDevice(
                    "client", "openid", BASE, TOKEN, prompt -> fail("unexpected device prompt"),
                    nanos -> fail("unexpected poll")));
            assertEquals("InvalidDeviceCodeResponse", error.getErrorCode());
            assertFalse(error.getMessage().contains("ABCD"));
            assertNull(error.getCause());
        }
    }

    @Test
    void rejectsIncompleteOrUnusableResponsesWithASanitizedCredentialError() {
        for (String body : Arrays.asList(null, "", "null", "[]", "{}", "malformed",
                "{\"verification_uri_complete\":\"" + COMPLETE + "\"}",
                "{\"device_code\":\" \",\"verification_uri_complete\":\"" + COMPLETE + "\"}",
                "{\"device_code\":123,\"verification_uri_complete\":\"" + COMPLETE + "\"}",
                "{\"device_code\":\"device-secret\",\"verification_uri\":\"" + BASE + "\"}",
                "{\"device_code\":\"device-secret\",\"user_code\":\"ABCD\"}",
                "{\"device_code\":\"device-secret\",\"verification_uri_complete\":123}",
                "{\"device_code\":\"device-secret\",\"verification_uri_complete\":\"/relative\"}",
                "{\"device_code\":\"device-secret\",\"verification_uri_complete\":\"file:///tmp/example\"}")) {
            assertInvalid(body);
        }
        for (long interval : Arrays.asList(-1L, 0L)) {
            JsonObject json = new JsonObject();
            json.addProperty("device_code", "device-secret");
            json.addProperty("verification_uri_complete", COMPLETE);
            json.addProperty("interval", interval);
            assertInvalid(json.toString());
        }
    }

    @Test
    void invalidDeviceUrlAndMalformedIntervalsHaveNoCredentialBearingCause() {
        assertInvalid(deviceBody("").replace(COMPLETE, "https://issuer.test/private device-secret"));
        assertInvalid(deviceBody(",\"interval\":\"device-secret\""));
        assertInvalid(deviceBody(",\"interval\":{}"));
    }

    @Test
    void clockFailureAfterDeviceResponseIsNotReportedAsMalformedInput() {
        IllegalStateException clockFailure = new IllegalStateException("clock unavailable");
        Clock clock = new PollClock() {
            private boolean started;
            @Override public Instant instant() {
                if (started) throw clockFailure;
                started = true;
                return START;
            }
        };
        OAuth2TokenClient client = new OAuth2TokenClient(request -> new HttpResponse(200, deviceBody("")), clock);
        assertSame(clockFailure, assertThrows(IllegalStateException.class, () -> client.getDeviceCode("client", "openid", BASE)));
    }

    private void assertInvalid(String body) {
        CredentialException error = assertThrows(CredentialException.class, () -> read(body));
        assertEquals("InvalidDeviceCodeResponse", error.getErrorCode());
        assertFalse(error.getMessage().contains("device-secret"));
        assertNull(error.getCause());
    }

    private static final String TOKEN = "https://issuer.test/token";
    private static final Instant START = Instant.ofEpochSecond(1_800_000_000L);

    private static class PollClock extends Clock {
        private Instant now = START;
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        void advance(long nanos) { now = now.plusNanos(nanos); }
    }

    private static String deviceBody(String fields) {
        return "{\"device_code\":\"device-secret\",\"verification_uri_complete\":\"" + COMPLETE + "\"" + fields + "}";
    }

    @Test
    void slowsAllFollowingPollsCumulativelyButKeepsTheIntervalForPending() throws InterruptedException {
        PollClock clock = new PollClock();
        List<Long> polls = new ArrayList<>();
        List<String> errors = Arrays.asList("slow_down", "authorization_pending", "slow_down");
        OAuth2TokenClient client = new OAuth2TokenClient(request -> {
            if (BASE.equals(request.getUrl())) return new HttpResponse(200, deviceBody(""));
            assertEquals(TOKEN, request.getUrl());
            polls.add(clock.instant().getEpochSecond() - START.getEpochSecond());
            if (polls.size() <= errors.size()) throw new ClientException(errors.get(polls.size() - 1), "wait");
            return new HttpResponse(200, "{\"access_token\":\"ok\",\"token_type\":\"Bearer\",\"expires_in\":300}");
        }, clock);
        assertEquals("ok", client.authorizeDevice("client", "openid", BASE, TOKEN, prompt -> {}, clock::advance).getAccessToken());
        assertEquals(Arrays.asList(5L, 15L, 25L, 40L), polls);
    }

    @Test
    void legacyOneShotPollStillReturnsNullForBothRetryableErrorsAndTerminalErrorsPropagate() {
        for (String code : Arrays.asList("authorization_pending", "slow_down", "access_denied", "expired_token")) {
            PollClock clock = new PollClock();
            ClientException failure = new ClientException(400, code, "error", "request-id");
            OAuth2TokenClient client = new OAuth2TokenClient(request -> {
                if (BASE.equals(request.getUrl())) return new HttpResponse(200, deviceBody(""));
                throw failure;
            }, clock);
            if (code.equals("slow_down") || code.equals("authorization_pending")) {
                assertNull(client.getTokenByDeviceCode("client", "device-secret", TOKEN));
            } else {
                ClientException denied = assertThrows(ClientException.class, () -> client.authorizeDevice(
                        "client", "openid", BASE, TOKEN, prompt -> {}, clock::advance));
                assertEquals(code, denied.getErrorCode());
                assertEquals(400, denied.getStatusCode());
                assertEquals("request-id", denied.getRequestId());
            }
        }
    }

    @Test
    void maximumPollingIntervalStopsAtDeviceExpiry() {
        PollClock clock = new PollClock();
        OAuth2TokenClient client = new OAuth2TokenClient(request -> {
            assertEquals(BASE, request.getUrl());
            return new HttpResponse(200, deviceBody(",\"expires_in\":60,\"interval\":" + Long.MAX_VALUE));
        }, clock);
        CredentialException timeout = assertThrows(CredentialException.class, () -> client.authorizeDevice(
                "client", "openid", BASE, TOKEN, prompt -> {}, clock::advance));
        assertEquals("DeviceAuthorizationTimeout", timeout.getErrorCode());
        assertEquals(START.plusSeconds(60), clock.instant());
    }

    @Test
    void relativeAbsoluteAndLocalDeadlinesAllLimitPollingIncludingTimeSpentPrompting() {
        for (String fields : Arrays.asList(",\"expires_in\":40,\"expires_at\":1800000060",
                ",\"expires_in\":60,\"expires_at\":1800000040", "")) {
            PollClock clock = new PollClock();
            List<Long> polls = new ArrayList<>();
            long deadline = fields.isEmpty() ? 180 : 40;
            OAuth2TokenClient client = new OAuth2TokenClient(request -> {
                if (BASE.equals(request.getUrl())) return new HttpResponse(200, deviceBody(",\"interval\":3" + fields));
                polls.add(clock.instant().getEpochSecond() - START.getEpochSecond());
                throw new ClientException("slow_down", "wait");
            }, clock);
            CredentialException error = assertThrows(CredentialException.class, () -> client.authorizeDevice(
                    "client", "openid", BASE, TOKEN, prompt -> clock.now = START.plusSeconds(deadline - 7), clock::advance));
            assertEquals("DeviceAuthorizationTimeout", error.getErrorCode());
            assertEquals(Arrays.asList(deadline - 4), polls);
            assertEquals(START.plusSeconds(deadline), clock.instant());
        }
    }

    @Test
    void rejectsInvalidDeviceLifetimesAndSkipsPollWhenTheCodeExpiresDuringPromptOrWait() {
        for (String fields : Arrays.asList(",\"expires_in\":0", ",\"expires_in\":-1", ",\"expires_at\":0",
                ",\"expires_at\":1800000000", ",\"expires_in\":1")) {
            PollClock clock = new PollClock();
            OAuth2TokenClient client = new OAuth2TokenClient(request -> {
                clock.now = START.plusSeconds(2);
                return new HttpResponse(200, deviceBody(fields));
            }, clock);
            CredentialException error = assertThrows(CredentialException.class, () -> client.getDeviceCode("client", "openid", BASE));
            assertEquals("InvalidDeviceCodeResponse", error.getErrorCode());
        }
        for (boolean expiresDuringPrompt : new boolean[]{true, false}) {
            PollClock clock = new PollClock();
            AtomicInteger requests = new AtomicInteger();
            OAuth2TokenClient client = new OAuth2TokenClient(request -> {
                requests.incrementAndGet();
                return new HttpResponse(200, deviceBody(",\"expires_in\":4"));
            }, clock);
            CredentialException error = assertThrows(CredentialException.class, () -> client.authorizeDevice(
                    "client", "openid", BASE, TOKEN, prompt -> {
                        if (expiresDuringPrompt) clock.now = START.plusSeconds(4);
                    }, clock::advance));
            assertEquals("DeviceAuthorizationTimeout", error.getErrorCode());
            assertEquals(1, requests.get());
        }
    }
}

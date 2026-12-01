package com.cloud_idaas.core.http;

import com.cloud_idaas.core.config.HttpConfiguration;
import com.cloud_idaas.core.exception.ClientException;
import com.cloud_idaas.core.exception.ServerException;
import com.cloud_idaas.core.util.StringUtil;
import okhttp3.*;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;


public class DefaultOKHttpClientImp implements HttpClient {

    private static final HttpConfiguration DEFAULT_CONFIG = new HttpConfiguration();

    private final int connectTimeout;

    private final int readTimeout;

    private final OkHttpClient okHttpClient;

    private final HttpConfiguration configuration;

    public DefaultOKHttpClientImp(Builder builder){
        this.connectTimeout = builder.connectTimeout == null ? 5000 : builder.connectTimeout;
        this.readTimeout = builder.readTimeout == null ? 10000 : builder.readTimeout;
        this.configuration = builder.configuration;
        OkHttpClient.Builder client = new OkHttpClient.Builder()
                .connectTimeout(connectTimeout, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeout, TimeUnit.MILLISECONDS)
                .eventListenerFactory(call -> {
                    RequestProgress progress = call.request().tag(RequestProgress.class);
                    return progress == null ? EventListener.NONE : progress;
                })
                .followRedirects(true);
        if (configuration != null && (configuration.getTrustManager() != null || configuration.getUnsafeIgnoreSSLCert())) {
            boolean unsafe = configuration.getUnsafeIgnoreSSLCert();
            javax.net.ssl.X509TrustManager trust = unsafe ? SSLSocketFactoryProvider.getX509TrustManager(true) : configuration.getTrustManager();
            try {
                javax.net.ssl.SSLContext tls = javax.net.ssl.SSLContext.getInstance("TLS");
                tls.init(null, new javax.net.ssl.TrustManager[]{trust}, null);
                client.sslSocketFactory(tls.getSocketFactory(), trust);
            } catch (java.security.GeneralSecurityException failure) {
                throw HttpErrors.classifiedFailure("Cannot initialize TLS context", failure);
            }
            if (unsafe) client.hostnameVerifier(SSLSocketFactoryProvider.getHostnameVerifier(true));
        }
        this.okHttpClient = client.build();
    }

    private DefaultOKHttpClientImp(DefaultOKHttpClientImp original, int connect, int read) {
        this.configuration = original.configuration;
        this.connectTimeout = connect;
        this.readTimeout = read;
        this.okHttpClient = original.okHttpClient.newBuilder().connectTimeout(connect, TimeUnit.MILLISECONDS)
                .readTimeout(read, TimeUnit.MILLISECONDS).build();
    }

    /**
     * Lets external SDKs such as the Akless adapters derive per-call timeouts while sharing
     * the original connection pool, dispatcher and already validated TLS and UA settings.
     */
    public DefaultOKHttpClientImp withTimeouts(int connectTimeout, int readTimeout) {
        if (this.connectTimeout == connectTimeout && this.readTimeout == readTimeout) return this;
        return new DefaultOKHttpClientImp(this, connectTimeout, readTimeout);
    }

    boolean hasExplicitConfiguration() { return configuration != null; }

    public static Builder builder(){
        return new Builder();
    }

    @Override
    public HttpResponse send(HttpRequest httpRequest) {
        Request request = prepareRequest(httpRequest);
        return executeRequest(request, httpRequest.isRedactErrorBody());
    }

    private Request prepareRequest(HttpRequest httpRequest) {
        Request.Builder builder = new Request.Builder().tag(RequestProgress.class, new RequestProgress());
        // OkHttp may quote an entire URL, header or form value in validation errors.
        String field = "headers";
        try {
            addHeaderToRequest(builder, httpRequest);
            field = "URL";
            builder.url(httpRequest.getUrl());
            field = "body";
            HttpMethod method = httpRequest.getMethod();
            if (method == HttpMethod.GET) return builder.get().build();
            RequestBody body = buildRequestBody(httpRequest);
            return (method == HttpMethod.POST ? builder.post(body) : builder.put(body)).build();
        } catch (TransportHeaders.InvalidUserAgent invalid) {
            throw new HttpErrors.InvalidRequest(invalid.getMessage());
        } catch (IllegalArgumentException invalid) {
            throw new HttpErrors.InvalidRequest("Invalid HTTP request " + field);
        }
    }

    private void addHeaderToRequest(Request.Builder requestBuilder, HttpRequest httpRequest) {
        Map<String, List<String>> headers = TransportHeaders.withUserAgent(httpRequest, configuration == null ? DEFAULT_CONFIG : configuration);
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            requestBuilder.header(entry.getKey(), String.join(",", entry.getValue()));
        }
    }

    private RequestBody buildRequestBody(HttpRequest httpRequest){
        if (httpRequest.getContentType() == null){
                return RequestBody.create(new byte[]{}, null);
        } else if (httpRequest.getContentType() == ContentType.FORM){
            Map<String, List<String>> formBodyParams = httpRequest.getFormBody();
            if (formBodyParams == null || formBodyParams.isEmpty()){
                return RequestBody.create(new byte[]{}, MediaType.parse(httpRequest.getContentType().getType()));
            } else {
                FormBody.Builder formBodyBuilder = new FormBody.Builder();
                for (String key : formBodyParams.keySet()) {
                    for (String value : formBodyParams.get(key)) {
                        formBodyBuilder.add(key, value);
                    }
                }
                return formBodyBuilder.build();
            }
        } else {
            if (StringUtil.isEmpty(httpRequest.getBody())){
                return RequestBody.create(new byte[]{}, MediaType.parse(httpRequest.getContentType().getType()));
            } else {
                return RequestBody.create(httpRequest.getBody(), MediaType.parse(httpRequest.getContentType().getType()));
            }
        }
    }

    private enum TimeoutStage { UNKNOWN, CONNECT, READ }

    private static final class RequestProgress extends EventListener {
        private volatile TimeoutStage stage = TimeoutStage.UNKNOWN;

        @Override public void connectStart(Call call, java.net.InetSocketAddress address, java.net.Proxy proxy) {
            stage = TimeoutStage.CONNECT;
        }

        @Override public void connectionAcquired(Call call, Connection connection) {
            stage = TimeoutStage.UNKNOWN;
        }

        @Override public void requestHeadersEnd(Call call, Request request) {
            if (request.body() == null) stage = TimeoutStage.READ;
        }

        @Override public void requestBodyEnd(Call call, long bytes) {
            stage = TimeoutStage.READ;
        }
    }

    private static RuntimeException ioFailure(IOException error, TimeoutStage stage, String operation) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                // If an interceptor supplied the exception before any network event, preserve known legacy hints.
                String hint = stage == TimeoutStage.UNKNOWN && cause.getMessage() != null
                        ? cause.getMessage().toLowerCase(java.util.Locale.ROOT) : "";
                if (stage == TimeoutStage.CONNECT || hint.contains("connect"))
                    return new ClientException("Connect Timeout", "HTTP connection timed out");
                if (stage == TimeoutStage.READ || hint.contains("read"))
                    return new ServerException("Read Timeout", "HTTP read timed out");
                return new ServerException("Request Timeout", "HTTP request timed out");
            }
            if (cause instanceof ConnectException && cause.getMessage() != null
                    && cause.getMessage().toLowerCase(java.util.Locale.ROOT).contains("timed out"))
                return new ClientException("Connect Timeout", "HTTP connection timed out");
            // OkHttp call timeouts use InterruptedIOException, unlike cancellation or thread interruption.
            if (cause instanceof java.io.InterruptedIOException && "timeout".equals(cause.getMessage()))
                return new ServerException("Request Timeout", "HTTP request timed out");
        }
        return HttpErrors.classifiedFailure(operation, error);
    }

    private HttpResponse executeRequest(Request request, boolean redactErrorBody) {
        try (Response response = okHttpClient.newCall(request).execute()) {
            final int responseCode = response.code();
            String requestId = response.header("x-acs-request-id", response.header("x-request-id"));
            if (redactErrorBody && !response.isSuccessful()) {
                throw HttpErrors.from(responseCode, null, requestId);
            }
            final String body;
            try {
                body = Objects.requireNonNull(response.body()).string();
            } catch (IOException truncated) {
                if (!response.isSuccessful()) throw HttpErrors.from(responseCode, null, requestId);
                throw ioFailure(truncated, TimeoutStage.READ, "Incomplete HTTP response");
            }
            if (!response.isSuccessful()) throw HttpErrors.from(responseCode, body, requestId);
            return new HttpResponse(responseCode, body);
        } catch (IOException e) {
            RequestProgress progress = request.tag(RequestProgress.class);
            throw ioFailure(e, progress.stage, "HTTP transport failed");
        }
    }

    public static final class Builder {
        private Integer connectTimeout;
        private Integer readTimeout;
        private HttpConfiguration configuration;

        Builder configuration(HttpConfiguration configuration) {
            this.configuration = configuration;
            return this;
        }

        public Builder connectTimeout(Integer connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        public Builder readTimeout(Integer readTimeout) {
            this.readTimeout = readTimeout;
            return this;
        }

        public DefaultOKHttpClientImp build(){
            return new DefaultOKHttpClientImp(this);
        }
    }

}

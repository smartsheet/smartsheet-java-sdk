/*
 * Copyright (C) 2025 Smartsheet
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.smartsheet.api.internal.http;

import com.smartsheet.api.Trace;
import com.smartsheet.api.internal.http.ScriptedHttpServer.RecordedRequest;
import com.smartsheet.api.internal.http.ScriptedHttpServer.Reply;
import org.apache.commons.io.IOUtils;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.smartsheet.api.internal.http.DefaultHttpClientRetryTest.request;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Characterization tests for what {@link DefaultHttpClient} actually puts on the wire and how it maps what comes
 * back: HTTP methods and bodies, request headers (including those added by the HTTP library), response mapping,
 * compression, redirects, connection reuse, trace logging, the documented extension points and the proxy sample
 * from ADVANCED.md.
 */
class DefaultHttpClientWireBehaviorTest {

    private static final String BODY = "{\"name\":\"value\"}";

    private ScriptedHttpServer server;

    @BeforeEach
    void setUp() throws Exception {
        server = new ScriptedHttpServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.close();
        DefaultHttpClient.setTraceStream(System.out);
    }

    private static byte[] read(HttpResponse response) throws IOException {
        return IOUtils.toByteArray(response.getEntity().getContent());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Methods and bodies
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"GET", "POST", "PUT", "PATCH", "DELETE"})
    void sendsMethodAndBodyWithKnownLength(HttpMethod method) throws Exception {
        boolean hasBody = method != HttpMethod.GET;
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpRequest request = request(method, server.url("/methods?a=1&b=two"), hasBody ? BODY : null);
            request.getHeaders().put("Content-Type", "application/json");
            HttpResponse response = client.request(request);
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            RecordedRequest sent = server.request(0);
            assertThat(sent.method()).isEqualTo(method.name());
            assertThat(sent.uri()).isEqualTo("/methods?a=1&b=two");
            if (hasBody) {
                assertThat(sent.bodyAsString()).isEqualTo(BODY);
                assertThat(sent.header("Content-Type")).isEqualTo("application/json");
                // the SDK declares a fixed length; the body is not sent chunked
                assertThat(sent.header("Content-Length")).isEqualTo(String.valueOf(BODY.length()));
                assertThat(sent.header("Transfer-Encoding")).isNull();
            } else {
                assertThat(sent.body()).isEmpty();
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"POST", "PUT", "PATCH", "DELETE"})
    void sendsBinaryBodyUnmodified(HttpMethod method) throws Exception {
        byte[] bytes = new byte[1024];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        HttpRequest request = request(method, server.url("/binary"), null);
        HttpEntity entity = new HttpEntity();
        entity.setContent(new java.io.ByteArrayInputStream(bytes));
        entity.setContentLength(bytes.length);
        request.setEntity(entity);
        request.getHeaders().put("Content-Type", "application/octet-stream");
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            client.request(request);
            client.releaseConnection();
        }

        assertThat(server.request(0).body()).isEqualTo(bytes);
        assertThat(server.request(0).header("Content-Type")).isEqualTo("application/octet-stream");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Request headers
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void sendsCustomHeadersAndTheHeadersAddedByTheHttpLibrary() throws Exception {
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            client.request(request(HttpMethod.GET, server.url("/headers"), null));
            client.releaseConnection();
        }

        RecordedRequest sent = server.request(0);
        assertThat(sent.header("X-Custom")).isEqualTo("custom-value");
        assertThat(sent.header("Host")).isEqualTo("127.0.0.1:" + server.port());
        assertThat(sent.header("Accept-Encoding")).containsIgnoringCase("gzip");
        assertThat(sent.header("Connection")).isEqualToIgnoringCase("keep-alive");
        assertThat(sent.header("User-Agent")).isNotBlank();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Response mapping
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void mapsStatusHeadersContentTypeLengthAndBody() throws Exception {
        String json = "{\"message\":\"hello\"}";
        server.enqueue(Reply.json(200, json).header("X-Reply", "reply-value"));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/response"), null));

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(response.getStatusText()).isEqualTo("HTTP/1.1 200 OK");
            assertThat(response.getHeaders()).containsEntry("X-Reply", "reply-value");
            assertThat(response.getEntity().getContentType()).startsWith("application/json");
            assertThat(response.getEntity().getContentLength()).isEqualTo(json.length());
            assertThat(new String(read(response), StandardCharsets.UTF_8)).isEqualTo(json);
            client.releaseConnection();
        }
    }

    @Test
    void mapsErrorStatusAndReasonPhrase() throws Exception {
        server.enqueue(Reply.json(404, "{\"errorCode\":1006,\"message\":\"Not Found\",\"refId\":\"r\"}"));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/missing"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(404);
            assertThat(response.getStatusText()).isEqualTo("HTTP/1.1 404 Not Found");
        }
    }

    @Test
    void decompressesGzipResponses() throws Exception {
        String json = "{\"message\":\"compressed hello compressed hello compressed hello\"}";
        server.enqueue(Reply.json(200, json).gzipped());
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/gzip"), null));

            assertThat(new String(read(response), StandardCharsets.UTF_8)).isEqualTo(json);
            client.releaseConnection();
        }
    }

    @Test
    void responseWithoutContentTypeIsAcceptedNow() throws Exception {
        // 4.x: NullPointerException, because the response mapping dereferenced the Content-Type header. 5.x returns a
        // null content type from the entity, which the SDK now handles. Intentional improvement, noted in the CHANGELOG.
        server.enqueue(Reply.json(200, "{}").contentType(null));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/no-content-type"), null));

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(read(response)).isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
            client.releaseConnection();
        }
    }

    @Test
    void waitsForSlowResponsesWithoutAnImplicitShortTimeout() throws Exception {
        server.enqueue(Reply.json(200, "{}").delayedBy(1500));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/slow"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Redirects
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void followsRedirectsForGet() throws Exception {
        server.enqueue(Reply.json(302, "{}").header("Location", server.url("/target")), Reply.json(200, "{\"final\":true}"));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/start"), null));

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(new String(read(response), StandardCharsets.UTF_8)).isEqualTo("{\"final\":true}");
            client.releaseConnection();
        }

        assertThat(server.requests()).hasSize(2);
        assertThat(server.request(0).uri()).isEqualTo("/start");
        assertThat(server.request(1).method()).isEqualTo("GET");
        assertThat(server.request(1).uri()).isEqualTo("/target");
        assertThat(server.request(1).header("X-Custom")).isEqualTo("custom-value");
    }

    @Test
    void doesNotFollowFoundRedirectForPost() throws Exception {
        // Only the network behavior is pinned: a POST that is answered with 302 is not re-issued against the Location.
        // (Today the client then fails with a NullPointerException because that response carries no entity; that
        // outcome is incidental and deliberately not asserted here.)
        server.enqueue(Reply.json(302, "{}").header("Location", server.url("/target")), Reply.json(200, "{\"final\":true}"));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            try {
                client.request(request(HttpMethod.POST, server.url("/start"), BODY));
            } catch (RuntimeException ignored) {
                // see above
            }
            client.releaseConnection();
        }

        assertThat(server.requests()).hasSize(1);
        assertThat(server.request(0).method()).isEqualTo("POST");
        assertThat(server.request(0).uri()).isEqualTo("/start");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Connection reuse
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void reusesOneConnectionForSequentialRequests() throws Exception {
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            for (int i = 0; i < 30; i++) {
                HttpResponse response = client.request(request(HttpMethod.GET, server.url("/reuse/" + i), null));
                read(response);
                client.releaseConnection();
                assertThat(response.getStatusCode()).isEqualTo(200);
            }
        }

        assertThat(server.requests()).hasSize(30);
        Set<Integer> sourcePorts = new HashSet<>();
        for (RecordedRequest sent : server.requests()) {
            sourcePorts.add(sent.remotePort());
        }
        assertThat(sourcePorts).hasSize(1);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Trace logging
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void traceLogsTheHeadersThatWereActuallySentAndReceived() throws Exception {
        server.enqueue(Reply.json(200, "{\"message\":\"traced\"}").header("X-Reply", "reply-value"));
        ByteArrayOutputStream trace = new ByteArrayOutputStream();
        DefaultHttpClient.setTraceStream(trace);
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            client.setTraces(Trace.Request, Trace.Response);
            HttpRequest request = request(HttpMethod.GET, server.url("/trace"), null);
            request.getHeaders().put("Authorization", "Bearer abcdef123456");
            client.request(request);
            client.releaseConnection();
        }

        String output = trace.toString("UTF-8");
        assertThat(output)
                .contains("command:'GET " + server.url("/trace") + "'")
                .contains("'X-Custom':'custom-value'")
                // masked token: only the last 4 characters are shown
                .contains("'Authorization':'Bearer ****3456'")
                // headers that were not set by the SDK but added when the request was actually sent
                .contains("'Host':'127.0.0.1:" + server.port() + "'")
                .contains("'Accept-Encoding':")
                .contains("'Connection':")
                .contains("status:'HTTP/1.1 200 OK'")
                .contains("'X-Reply':'reply-value'");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Documented extension points (ADVANCED.md): subclass DefaultHttpClient
    // ---------------------------------------------------------------------------------------------------------

    private static final class HookedClient extends DefaultHttpClient {
        private final List<String> logged = new ArrayList<>();

        @Override
        public HttpUriRequestBase createApacheRequest(HttpRequest smartsheetRequest) {
            HttpUriRequestBase apacheRequest = super.createApacheRequest(smartsheetRequest);
            apacheRequest.addHeader("X-Injected", "from-override");
            return apacheRequest;
        }

        @Override
        public void logRequest(HttpUriRequestBase request, HttpEntitySnapshot requestEntity, HttpResponse response,
                               HttpEntitySnapshot responseEntity, long durationMillis) throws IOException {
            logged.add(request.getMethod() + " " + request.getPath() + " -> " + response.getStatusCode() +
                    " body=" + (responseEntity != null));
            super.logRequest(request, requestEntity, response, responseEntity, durationMillis);
        }
    }

    @Test
    void honorsOverridesOfCreateApacheRequestAndLogRequest() throws Exception {
        try (HookedClient client = new HookedClient()) {
            HttpResponse response = client.request(request(HttpMethod.POST, server.url("/hooks"), BODY));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.request(0).header("X-Injected")).isEqualTo("from-override");
            assertThat(server.request(0).header("X-Custom")).isEqualTo("custom-value");
            assertThat(client.logged).containsExactly("POST /hooks -> 200 body=true");
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // The ProxyHttpClient sample from ADVANCED.md, verbatim apart from being nested in this test
    // ---------------------------------------------------------------------------------------------------------

    private static final class ProxyHttpClient extends DefaultHttpClient {

        private final String proxyHost;
        private final Integer proxyPort;

        ProxyHttpClient(String proxyHost, Integer proxyPort) {
            this.proxyHost = proxyHost;
            this.proxyPort = proxyPort;
        }

        /**
         * Override this method to inject additional headers, or setup proxy information on the request.
         */
        @Override
        public HttpUriRequestBase createApacheRequest(HttpRequest smartsheetRequest) {
            HttpUriRequestBase apacheHttpRequest = super.createApacheRequest(smartsheetRequest);

            RequestConfig.Builder builder = RequestConfig.custom();
            if (apacheHttpRequest.getConfig() != null) {
                builder = RequestConfig.copy(apacheHttpRequest.getConfig());
            }
            HttpHost proxy = new HttpHost("http", proxyHost, proxyPort);
            builder.setProxy(proxy);
            RequestConfig config = builder.build();
            apacheHttpRequest.setConfig(config);
            return apacheHttpRequest;
        }
    }

    @Test
    void proxySampleRoutesRequestsThroughTheProxy() throws Exception {
        // the "proxy" is the scripted server; the target host does not exist and is never resolved by the client
        try (ProxyHttpClient client = new ProxyHttpClient("127.0.0.1", server.port())) {
            HttpResponse response = client.request(request(HttpMethod.GET, "http://smartsheet.invalid/1.1/sheets/1?x=y", null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
        }

        assertThat(server.requests()).hasSize(1);
        // a proxied request carries the absolute target URL on the request line and the real target in Host
        assertThat(server.request(0).uri()).isEqualTo("http://smartsheet.invalid/1.1/sheets/1?x=y");
        assertThat(server.request(0).header("Host")).isEqualTo("smartsheet.invalid");
        assertThat(server.request(0).header("X-Custom")).isEqualTo("custom-value");
    }
}

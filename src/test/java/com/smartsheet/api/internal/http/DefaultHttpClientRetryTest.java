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

import com.smartsheet.api.internal.http.RawSocketServer.Action;
import com.smartsheet.api.internal.http.ScriptedHttpServer.Reply;
import com.smartsheet.api.internal.json.JacksonJsonSerializer;
import com.smartsheet.api.models.Error;
import org.apache.commons.io.IOUtils;
import org.apache.http.Header;
import org.apache.http.HttpEntityEnclosingRequest;
import org.apache.http.HttpVersion;
import org.apache.http.NoHttpResponseException;
import org.apache.http.client.ClientProtocolException;
import org.apache.http.client.NonRepeatableRequestException;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.message.BasicStatusLine;
import org.apache.http.protocol.HttpContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Characterization tests for {@link DefaultHttpClient}'s own retry behavior: the Smartsheet error codes 4001-4004,
 * the backoff calculation, and the retry of POST/PATCH requests that get an empty response from the server.
 * <p>
 * These tests pin down today's behavior so that it can be proven unchanged after the underlying Apache HttpClient is
 * upgraded. They deliberately include current quirks (see {@link #previousAttemptsIsAlwaysOneAcrossRetries}).
 */
class DefaultHttpClientRetryTest {

    private static final String OK_JSON = "{\"message\":\"SUCCESS\"}";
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
    }

    /**
     * Client whose backoff is fast and recorded, so retry tests do not sleep for seconds.
     */
    private static final class RecordingClient extends DefaultHttpClient {
        private final List<Integer> previousAttempts = new ArrayList<>();
        private final List<Integer> errorCodes = new ArrayList<>();

        @Override
        public long calcBackoff(int previousAttempts, long totalElapsedTimeMillis, Error error) {
            this.previousAttempts.add(previousAttempts);
            this.errorCodes.add(error.getErrorCode());
            return 5;
        }
    }

    private static Reply smartsheetError(int status, int errorCode) {
        return Reply.json(status, "{\"errorCode\":" + errorCode + ",\"message\":\"error " + errorCode + "\",\"refId\":\"ref\"}");
    }

    static HttpRequest request(HttpMethod method, String url, String body) {
        HttpRequest request = new HttpRequest();
        request.setUri(URI.create(url));
        request.setMethod(method);
        request.setHeaders(new HashMap<>());
        request.getHeaders().put("X-Custom", "custom-value");
        if (body != null) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            HttpEntity entity = new HttpEntity();
            entity.setContentType("application/json");
            entity.setContent(new ByteArrayInputStream(bytes));
            entity.setContentLength(bytes.length);
            request.setEntity(entity);
        }
        return request;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Smartsheet error-code retries (4001-4004)
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"4001,503", "4002,500", "4003,429", "4004,500"})
    void retriesRetryableSmartsheetErrorCode(int errorCode, int httpStatus) throws Exception {
        server.enqueue(smartsheetError(httpStatus, errorCode), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.POST, server.url("/retry"), BODY));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.requests()).hasSize(2);
            // the retry re-sends the same request, including headers and body
            for (ScriptedHttpServer.RecordedRequest sent : server.requests()) {
                assertThat(sent.method()).isEqualTo("POST");
                assertThat(sent.uri()).isEqualTo("/retry");
                assertThat(sent.header("X-Custom")).isEqualTo("custom-value");
                assertThat(sent.bodyAsString()).isEqualTo(BODY);
            }
            assertThat(client.previousAttempts).containsExactly(1);
            assertThat(client.errorCodes).containsExactly(errorCode);
        }
    }

    @Test
    void retriesGetWithoutBody() throws Exception {
        server.enqueue(smartsheetError(429, 4003), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/retry"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.requests()).hasSize(2);
        }
    }

    @Test
    void previousAttemptsIsAlwaysOneAcrossRetries() throws Exception {
        // Current behavior worth knowing: the attempt counter is re-initialized on every pass of the retry loop, so
        // calcBackoff always receives previousAttempts == 1 and the backoff never actually grows. This is pinned here
        // so that the HttpClient upgrade neither fixes nor worsens it by accident.
        server.enqueue(smartsheetError(429, 4003), smartsheetError(429, 4003), smartsheetError(503, 4001), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/retry"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.requests()).hasSize(4);
            assertThat(client.previousAttempts).containsExactly(1, 1, 1);
            assertThat(client.errorCodes).containsExactly(4003, 4003, 4001);
        }
    }

    @Test
    void doesNotRetryOtherSmartsheetErrorCodes() throws Exception {
        server.enqueue(smartsheetError(401, 1002), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/no-retry"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(401);
            assertThat(server.requests()).hasSize(1);
            assertThat(client.previousAttempts).isEmpty();
        }
    }

    @Test
    void doesNotRetryNonJsonErrorBody() throws Exception {
        server.enqueue(Reply.json(503, "Service Unavailable").contentType("text/plain"), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/no-retry"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(503);
            assertThat(server.requests()).hasSize(1);
            assertThat(client.previousAttempts).isEmpty();
        }
    }

    @Test
    void doesNotRetryUnparseableJsonErrorBody() throws Exception {
        server.enqueue(Reply.json(500, "this is not json"), Reply.json(200, OK_JSON));
        try (RecordingClient client = new RecordingClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/no-retry"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(500);
            assertThat(server.requests()).hasSize(1);
        }
    }

    @Test
    void stopsRetryingWhenBackoffExceedsMaxRetryTime() throws Exception {
        server.enqueue(smartsheetError(429, 4003), Reply.json(200, OK_JSON));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            client.setMaxRetryTimeMillis(1);
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/give-up"), null));
            client.releaseConnection();

            // the real calcBackoff returns -1 (2000+ ms backoff > 1 ms budget): the error response is returned as-is
            assertThat(response.getStatusCode()).isEqualTo(429);
            assertThat(server.requests()).hasSize(1);
        }
    }

    @Test
    void retriesWithRealBackoffSleepWithinConfiguredWindow() throws Exception {
        server.enqueue(smartsheetError(429, 4003), Reply.json(200, OK_JSON));
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            long start = System.currentTimeMillis();
            HttpResponse response = client.request(request(HttpMethod.GET, server.url("/real-backoff"), null));
            client.releaseConnection();
            long elapsed = System.currentTimeMillis() - start;

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.requests()).hasSize(2);
            // first backoff is 2^1 * 1000 ms plus 0-999 ms of jitter
            assertThat(elapsed).isGreaterThanOrEqualTo(2000L);
        }
    }

    @Test
    void calcBackoffGrowsExponentiallyWithJitter() throws Exception {
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            for (int run = 0; run < 20; run++) {
                assertThat(client.calcBackoff(1, 0, null)).isBetween(2000L, 2999L);
                assertThat(client.calcBackoff(2, 0, null)).isBetween(4000L, 4999L);
                assertThat(client.calcBackoff(3, 0, null)).isBetween(8000L, 8999L);
            }
        }
    }

    @Test
    void calcBackoffReturnsMinusOneWhenBudgetWouldBeExceeded() throws Exception {
        try (DefaultHttpClient client = new DefaultHttpClient()) {
            client.setMaxRetryTimeMillis(5000);
            assertThat(client.calcBackoff(1, 0, null)).isNotNegative();
            assertThat(client.calcBackoff(1, 3000, null)).isEqualTo(-1L);
            assertThat(client.calcBackoff(3, 0, null)).isEqualTo(-1L);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Empty server response (NoHttpResponseException) - real connections that are closed without a reply
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"POST", "PATCH"})
    void retriesPostAndPatchWhenServerClosesConnectionWithoutResponse(HttpMethod method) throws Exception {
        try (RawSocketServer raw = new RawSocketServer(Action.DROP, Action.RESPOND);
                DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(method, raw.url("/empty-response"), BODY));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(raw.connections()).hasSize(2);
            for (RawSocketServer.Connection connection : raw.connections()) {
                assertThat(connection.requestLine()).startsWith(method + " /empty-response ");
                assertThat(new String(connection.body(), StandardCharsets.UTF_8)).isEqualTo(BODY);
            }
        }
    }

    @Test
    void retriesGetWhenServerClosesConnectionWithoutResponse() throws Exception {
        try (RawSocketServer raw = new RawSocketServer(Action.DROP, Action.RESPOND);
                DefaultHttpClient client = new DefaultHttpClient()) {
            HttpResponse response = client.request(request(HttpMethod.GET, raw.url("/empty-response"), null));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(raw.connections()).hasSize(2);
        }
    }

    @ParameterizedTest
    @CsvSource({"PUT", "DELETE"})
    void doesNotRetryPutOrDeleteWithBodyWhenServerClosesConnectionWithoutResponse(HttpMethod method) throws Exception {
        // The comment in DefaultHttpClient says "all other methods are retried by the http client"; in practice the
        // underlying client treats entity-carrying requests as non-idempotent, so PUT and DELETE surface the failure.
        try (RawSocketServer raw = new RawSocketServer(Action.DROP, Action.RESPOND);
                DefaultHttpClient client = new DefaultHttpClient()) {
            HttpRequest request = request(method, raw.url("/empty-response"), BODY);

            assertThatThrownBy(() -> client.request(request))
                    .isInstanceOf(HttpClientException.class)
                    .hasRootCauseInstanceOf(NoHttpResponseException.class);
            client.releaseConnection();
            assertThat(raw.connections()).hasSize(1);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Exception translation, driven through an injected Apache client (deterministic, no sockets)
    // ---------------------------------------------------------------------------------------------------------

    private static CloseableHttpResponse okResponse() throws IOException {
        CloseableHttpResponse ok = mock(CloseableHttpResponse.class);
        when(ok.getStatusLine()).thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, 200, "OK"));
        when(ok.getAllHeaders()).thenReturn(new Header[0]);
        when(ok.getEntity()).thenReturn(new StringEntity(OK_JSON, ContentType.APPLICATION_JSON));
        return ok;
    }

    @Test
    void resetsBodyAndRetriesAfterNonRepeatableRequestException() throws Exception {
        CloseableHttpClient apache = mock(CloseableHttpClient.class);
        List<String> bodiesSeen = new ArrayList<>();
        CloseableHttpResponse ok = okResponse();
        when(apache.execute(any(HttpUriRequest.class), any(HttpContext.class))).thenAnswer(invocation -> {
            HttpUriRequest sent = invocation.getArgument(0);
            bodiesSeen.add(IOUtils.toString(((HttpEntityEnclosingRequest) sent).getEntity().getContent(), StandardCharsets.UTF_8));
            if (bodiesSeen.size() == 1) {
                // what the Apache retry layer throws when it wants to retry but the entity has been consumed
                throw new ClientProtocolException(new NonRepeatableRequestException("Cannot retry request"));
            }
            return ok;
        });

        try (DefaultHttpClient client = new DefaultHttpClient(apache, new JacksonJsonSerializer())) {
            HttpResponse response = client.request(request(HttpMethod.PUT, "http://127.0.0.1:1/never-used", BODY));

            assertThat(response.getStatusCode()).isEqualTo(200);
            verify(apache, times(2)).execute(any(HttpUriRequest.class), any(HttpContext.class));
            // the second attempt re-reads the complete original body
            assertThat(bodiesSeen).containsExactly(BODY, BODY);
        }
    }

    @Test
    void otherClientProtocolExceptionsBecomeHttpClientException() throws Exception {
        CloseableHttpClient apache = mock(CloseableHttpClient.class);
        when(apache.execute(any(HttpUriRequest.class), any(HttpContext.class)))
                .thenThrow(new ClientProtocolException("protocol problem"));

        try (DefaultHttpClient client = new DefaultHttpClient(apache, new JacksonJsonSerializer())) {
            assertThatThrownBy(() -> client.request(request(HttpMethod.GET, "http://127.0.0.1:1/x", null)))
                    .isInstanceOf(HttpClientException.class)
                    .hasCauseInstanceOf(ClientProtocolException.class);
            verify(apache, times(1)).execute(any(HttpUriRequest.class), any(HttpContext.class));
        }
    }

    @Test
    void ioExceptionsBecomeHttpClientException() throws Exception {
        CloseableHttpClient apache = mock(CloseableHttpClient.class);
        when(apache.execute(any(HttpUriRequest.class), any(HttpContext.class))).thenThrow(new IOException("boom"));

        try (DefaultHttpClient client = new DefaultHttpClient(apache, new JacksonJsonSerializer())) {
            assertThatThrownBy(() -> client.request(request(HttpMethod.GET, "http://127.0.0.1:1/x", null)))
                    .isInstanceOf(HttpClientException.class)
                    .hasCauseInstanceOf(IOException.class);
            verify(apache, times(1)).execute(any(HttpUriRequest.class), any(HttpContext.class));
        }
    }

    @Test
    void emptyResponseFromInjectedClientIsRetriedForPostButNotForGet() throws Exception {
        CloseableHttpClient apache = mock(CloseableHttpClient.class);
        CloseableHttpResponse ok = okResponse();
        when(apache.execute(any(HttpUriRequest.class), any(HttpContext.class)))
                .thenThrow(new NoHttpResponseException("The target server failed to respond"))
                .thenReturn(ok);

        try (DefaultHttpClient client = new DefaultHttpClient(apache, new JacksonJsonSerializer())) {
            HttpResponse response = client.request(request(HttpMethod.POST, "http://127.0.0.1:1/x", BODY));
            assertThat(response.getStatusCode()).isEqualTo(200);
            verify(apache, times(2)).execute(any(HttpUriRequest.class), any(HttpContext.class));
        }

        CloseableHttpClient failing = mock(CloseableHttpClient.class);
        when(failing.execute(any(HttpUriRequest.class), any(HttpContext.class)))
                .thenThrow(new NoHttpResponseException("The target server failed to respond"));
        try (DefaultHttpClient client = new DefaultHttpClient(failing, new JacksonJsonSerializer())) {
            assertThatThrownBy(() -> client.request(request(HttpMethod.GET, "http://127.0.0.1:1/x", null)))
                    .isInstanceOf(HttpClientException.class)
                    .hasCauseInstanceOf(NoHttpResponseException.class);
            verify(failing, times(1)).execute(any(HttpUriRequest.class), any(HttpContext.class));
        }
    }
}

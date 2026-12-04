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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.io.IOUtils;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.AbstractHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

/**
 * Test HTTP server that replays a script of canned replies in order and records every request it receives
 * (method, URI exactly as sent, headers, body bytes and the client's source port).
 * <p>
 * Unlike {@code HttpTestServer} it can answer the same request differently over time (e.g. 503 then 200), delay
 * a reply, compress it, omit the content type, and it exposes the request headers that were actually sent.
 */
public class ScriptedHttpServer implements AutoCloseable {

    /**
     * A canned reply.
     */
    public static final class Reply {
        private final int status;
        private final byte[] body;
        private String contentType = "application/json";
        private final Map<String, String> headers = new LinkedHashMap<>();
        private boolean gzip;
        private long delayMillis;

        private Reply(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }

        public static Reply json(int status, String body) {
            return new Reply(status, body.getBytes(StandardCharsets.UTF_8));
        }

        public static Reply bytes(int status, byte[] body) {
            return new Reply(status, body);
        }

        public Reply contentType(String type) {
            this.contentType = type;
            return this;
        }

        public Reply header(String name, String value) {
            this.headers.put(name, value);
            return this;
        }

        public Reply gzipped() {
            this.gzip = true;
            return this;
        }

        public Reply delayedBy(long millis) {
            this.delayMillis = millis;
            return this;
        }
    }

    /**
     * One request as seen by the server.
     */
    public static final class RecordedRequest {
        private final String method;
        private final String uri;
        private final Map<String, List<String>> headers;
        private final byte[] body;
        private final int remotePort;

        RecordedRequest(String method, String uri, Map<String, List<String>> headers, byte[] body, int remotePort) {
            this.method = method;
            this.uri = uri;
            this.headers = headers;
            this.body = body;
            this.remotePort = remotePort;
        }

        public String method() {
            return method;
        }

        /**
         * @return the request target exactly as it appeared on the request line (absolute-form when sent to a proxy)
         */
        public String uri() {
            return uri;
        }

        /**
         * @return all values of a header, looked up case-insensitively; empty if the header was not sent
         */
        public List<String> headers(String name) {
            List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
            return values == null ? Collections.<String>emptyList() : values;
        }

        /**
         * @return the single value of a header, or null if absent
         */
        public String header(String name) {
            List<String> values = headers(name);
            return values.isEmpty() ? null : values.get(0);
        }

        public Map<String, List<String>> allHeaders() {
            return headers;
        }

        public byte[] body() {
            return body;
        }

        public String bodyAsString() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public int remotePort() {
            return remotePort;
        }
    }

    private final Deque<Reply> script = new ConcurrentLinkedDeque<>();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private volatile Reply fallback = Reply.json(HttpServletResponse.SC_OK, "{}");
    private Server server;
    private ServerConnector connector;

    public void start() throws Exception {
        server = new Server();
        connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
        server.setHandler(new AbstractHandler() {
            @Override
            public void handle(String target, Request baseRequest, HttpServletRequest request, HttpServletResponse response)
                    throws IOException {
                record(baseRequest, request);
                Reply reply = script.poll();
                if (reply == null) {
                    reply = fallback;
                }
                write(reply, response);
                baseRequest.setHandled(true);
            }
        });
        server.start();
    }

    private void record(Request baseRequest, HttpServletRequest request) throws IOException {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name.toLowerCase(Locale.ROOT), new ArrayList<>(Collections.list(request.getHeaders(name))));
        }
        requests.add(new RecordedRequest(request.getMethod(), baseRequest.getOriginalURI(), headers,
                IOUtils.toByteArray(request.getInputStream()), request.getRemotePort()));
    }

    private static void write(Reply reply, HttpServletResponse response) throws IOException {
        if (reply.delayMillis > 0) {
            try {
                Thread.sleep(reply.delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        response.setStatus(reply.status);
        for (Map.Entry<String, String> header : reply.headers.entrySet()) {
            response.setHeader(header.getKey(), header.getValue());
        }
        if (reply.contentType != null) {
            response.setContentType(reply.contentType);
        }
        byte[] payload = reply.body;
        if (reply.gzip) {
            ByteArrayOutputStream compressed = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
                gzip.write(reply.body);
            }
            payload = compressed.toByteArray();
            response.setHeader("Content-Encoding", "gzip");
        }
        response.setContentLength(payload.length);
        response.getOutputStream().write(payload);
    }

    /**
     * Queue replies; they are served in order, one per request. Once exhausted the fallback reply is used.
     */
    public ScriptedHttpServer enqueue(Reply... replies) {
        Collections.addAll(script, replies);
        return this;
    }

    public ScriptedHttpServer fallbackTo(Reply reply) {
        this.fallback = reply;
        return this;
    }

    public List<RecordedRequest> requests() {
        return requests;
    }

    public RecordedRequest request(int index) {
        return requests.get(index);
    }

    public int port() {
        return connector.getLocalPort();
    }

    public String url(String path) {
        return "http://127.0.0.1:" + port() + path;
    }

    @Override
    public void close() throws Exception {
        if (server != null) {
            server.stop();
        }
    }
}

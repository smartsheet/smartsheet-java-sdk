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

import com.smartsheet.api.ServiceUnavailableException;
import com.smartsheet.api.Smartsheet;
import com.smartsheet.api.SmartsheetBuilder;
import com.smartsheet.api.SmartsheetException;
import com.smartsheet.api.internal.http.ScriptedHttpServer.Reply;
import com.smartsheet.api.internal.json.JacksonJsonSerializer;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.HttpHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Behavior of the default Apache client that {@link DefaultHttpClient} builds when none is supplied: how it copes with
 * connections that died while idle in the pool, and that it adds no retries of its own on top of the SDK's.
 */
class DefaultHttpClientConnectionTest {
    private static final String OK_JSON = "{\"message\":\"SUCCESS\",\"resultCode\":0}";

    /**
     * Answers its first connection's request with keep-alive, then resets that connection (TCP RST), as a proxy or load
     * balancer does when it drops an idle connection. Later connections are answered normally.
     */
    private static final class ResettingServer implements Closeable {
        private final ServerSocket server;
        final List<String> requestLines = new CopyOnWriteArrayList<>();
        /** Counted down once the first connection has been closed with a reset. */
        final CountDownLatch resetSent = new CountDownLatch(1);

        ResettingServer() throws IOException {
            server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(this::acceptLoop);
            acceptor.setDaemon(true);
            acceptor.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getLocalPort() + path;
        }

        private void acceptLoop() {
            int connections = 0;
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    int index = ++connections;
                    Thread handler = new Thread(() -> handle(socket, index));
                    handler.setDaemon(true);
                    handler.start();
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void handle(Socket socket, int index) {
            try {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                String requestLine = readRequest(in);
                while (requestLine != null) {
                    requestLines.add("#" + index + " " + requestLine);
                    byte[] body = OK_JSON.getBytes(StandardCharsets.UTF_8);
                    String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length +
                            "\r\nConnection: keep-alive\r\n\r\n";
                    out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                    out.write(body);
                    out.flush();
                    if (index == 1) {
                        // let the client read the response first, then make close() send a reset instead of a normal close
                        Thread.sleep(300);
                        socket.setSoLinger(true, 0);
                        socket.close();
                        resetSent.countDown();
                        return;
                    }
                    requestLine = readRequest(in);
                }
            } catch (IOException | InterruptedException e) {
                // the connection is gone; nothing to report
            }
        }

        /** Reads one request including its body, and returns its request line (or null at the end of the connection). */
        private static String readRequest(InputStream in) throws IOException {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int matched = 0;
            int b = in.read();
            while (b != -1) {
                head.write(b);
                boolean expected = (matched % 2 == 0) ? b == '\r' : b == '\n';
                matched = expected ? matched + 1 : 0;
                if (matched == 4) {
                    break;
                }
                b = in.read();
            }
            if (b == -1) {
                return null;
            }
            String text = head.toString("ISO-8859-1");
            int length = 0;
            for (String line : text.split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    length = Integer.parseInt(line.substring("content-length:".length()).trim());
                }
            }
            for (int i = 0; i < length; i++) {
                in.read();
            }
            return text.substring(0, text.indexOf("\r\n"));
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    @ParameterizedTest
    @CsvSource({"GET", "PUT", "DELETE", "POST", "PATCH"})
    void sendsRequestOnANewConnectionWhenThePooledOneWasResetWhileIdle(HttpMethod method) throws Exception {
        // HttpClient 4 retried these by resetting the request body; HttpClient 5 cannot, so the default client checks that
        // a pooled connection is alive before reusing it
        try (ResettingServer server = new ResettingServer();
                DefaultHttpClient client = new DefaultHttpClient()) {
            client.request(DefaultHttpClientRetryTest.request(HttpMethod.GET, server.url("/first"), null));
            client.releaseConnection();
            // wait until the server has reset the connection, then give the reset a moment to arrive; this is well inside
            // the 2s window in which HttpClient 4 would not re-check the connection
            assertThat(server.resetSent.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);

            String body = method == HttpMethod.GET ? null : "{\"a\":1}";
            HttpResponse response = client.request(DefaultHttpClientRetryTest.request(method, server.url("/second"), body));
            client.releaseConnection();

            assertThat(response.getStatusCode()).isEqualTo(200);
            assertThat(server.requestLines).hasSize(2);
            assertThat(server.requestLines.get(1)).startsWith("#2 " + method + " /second");
        }
    }

    @Test
    void defaultClientAddsNoRetryOfItsOwnForServiceUnavailable() throws Exception {
        // HttpClient 5 retries 503 by itself unless told not to; the SDK's own retry (error codes 4001-4004) must be the
        // only one. The error code used here is not one of those, so nothing at all may retry this request.
        ScriptedHttpServer server = new ScriptedHttpServer();
        server.start();
        try {
            server.enqueue(Reply.json(503, "{\"errorCode\":9999,\"message\":\"Service unavailable\"}"));
            server.enqueue(Reply.json(200, OK_JSON));
            Smartsheet smartsheet = new SmartsheetBuilder().setBaseURI(server.url("/2.0/")).setAccessToken("token").build();

            assertThatThrownBy(() -> smartsheet.sheetResources().getSheet(1L)).isInstanceOf(ServiceUnavailableException.class);
            assertThat(server.requests()).hasSize(1);
        } finally {
            server.close();
        }
    }

    /** A proxy that answers every request, which for an https target is the CONNECT that opens a tunnel, with 407. */
    private static final class RefusingProxy implements Closeable {
        private final ServerSocket server;
        final List<String> requestLines = new CopyOnWriteArrayList<>();

        RefusingProxy() throws IOException {
            server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(this::acceptLoop);
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    String requestLine = ResettingServer.readRequest(socket.getInputStream());
                    if (requestLine != null) {
                        requestLines.add(requestLine);
                    }
                    String reply = "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"proxy\"\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n";
                    OutputStream out = socket.getOutputStream();
                    out.write(reply.getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (IOException e) {
                    return;
                }
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    @Test
    void proxyThatRefusesTheTunnelEndsInAnSdkExceptionNotAnIllegalArgumentException() throws Exception {
        // the request HttpClient 5 reports for a refused tunnel is the proxy's CONNECT, not one of the SDK's methods
        try (RefusingProxy proxy = new RefusingProxy();
                DefaultHttpClient client = new DefaultHttpClient(
                        HttpClientBuilder.create().setProxy(new HttpHost("http", "127.0.0.1", proxy.port())).build(),
                        new JacksonJsonSerializer())) {
            Smartsheet smartsheet = new SmartsheetBuilder()
                    .setBaseURI("https://target.invalid/2.0/")
                    .setAccessToken("token")
                    .setHttpClient(client)
                    .build();

            assertThatThrownBy(() -> smartsheet.userResources().getCurrentUser()).isInstanceOf(SmartsheetException.class);
            assertThat(proxy.requestLines).containsExactly("CONNECT target.invalid:443 HTTP/1.1");
        }
    }
}

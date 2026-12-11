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

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Minimal socket-level HTTP/1.1 server used to produce the one failure a normal servlet container cannot:
 * a connection that is accepted, fully read, and then closed without any response (which an HTTP client reports
 * as an "empty response" / NoHttpResponseException).
 * <p>
 * Every accepted connection consumes the next scripted {@link Action}; once the script is exhausted all further
 * connections are answered with a 200 JSON response. Every connection is closed after it is handled.
 */
public class RawSocketServer implements Closeable {

    /**
     * What to do with an accepted connection.
     */
    public enum Action {
        /** read the whole request, then close the connection without writing anything */
        DROP,
        /** read the whole request, then answer 200 with a small JSON body */
        RESPOND
    }

    /**
     * What one connection sent.
     */
    public static final class Connection {
        private final String requestLine;
        private final byte[] body;

        Connection(String requestLine, byte[] body) {
            this.requestLine = requestLine;
            this.body = body;
        }

        public String requestLine() {
            return requestLine;
        }

        public byte[] body() {
            return body;
        }
    }

    private static final byte[] HEADER_END = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
    private static final String RESPONSE_BODY = "{\"message\":\"SUCCESS\"}";

    private final ServerSocket serverSocket;
    private final Deque<Action> script = new ConcurrentLinkedDeque<>();
    private final List<Connection> connections = new CopyOnWriteArrayList<>();

    public RawSocketServer(Action... actions) throws IOException {
        script.addAll(Arrays.asList(actions));
        serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread acceptor = new Thread(this::acceptLoop, "raw-socket-server");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try (Socket socket = serverSocket.accept()) {
                handle(socket);
            } catch (IOException e) {
                if (serverSocket.isClosed()) {
                    return;
                }
            }
        }
    }

    private void handle(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (!endsWithHeaderEnd(head.toByteArray())) {
            int next = in.read();
            if (next < 0) {
                return;
            }
            head.write(next);
        }
        String headText = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
        byte[] body = readBody(in, headText);
        connections.add(new Connection(headText.substring(0, headText.indexOf("\r\n")), body));

        Action action = script.poll();
        if (action == Action.DROP) {
            return;
        }
        byte[] payload = RESPONSE_BODY.getBytes(StandardCharsets.UTF_8);
        String head200 = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + payload.length +
                "\r\nConnection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head200.getBytes(StandardCharsets.ISO_8859_1));
        out.write(payload);
        out.flush();
    }

    private static boolean endsWithHeaderEnd(byte[] bytes) {
        int n = bytes.length;
        return n >= HEADER_END.length && Arrays.equals(Arrays.copyOfRange(bytes, n - HEADER_END.length, n), HEADER_END);
    }

    private static byte[] readBody(InputStream in, String headText) throws IOException {
        long length = 0;
        for (String line : headText.split("\r\n")) {
            if (line.toLowerCase().startsWith("content-length:")) {
                length = Long.parseLong(line.substring(line.indexOf(':') + 1).trim());
            }
        }
        byte[] body = new byte[(int) length];
        int read = 0;
        while (read < body.length) {
            int count = in.read(body, read, body.length - read);
            if (count < 0) {
                break;
            }
            read += count;
        }
        return body;
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String url(String path) {
        return "http://127.0.0.1:" + port() + path;
    }

    public List<Connection> connections() {
        return connections;
    }

    @Override
    public void close() throws IOException {
        serverSocket.close();
    }
}

/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package eu.esa.sar.cloud.opendata;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Minimal loopback HTTP server for offline tests of the open-data clients. */
final class LocalHttpServer implements AutoCloseable {

    /** One recorded request. */
    static final class Request {
        final String method;
        final String path;
        final String rawQuery;
        final Map<String, String> headers;
        final String body;

        Request(String method, String path, String rawQuery, Map<String, String> headers, String body) {
            this.method = method;
            this.path = path;
            this.rawQuery = rawQuery;
            this.headers = headers;
            this.body = body;
        }

        String header(String name) {
            return headers.get(name.toLowerCase());
        }

        /** Decoded query (or form body) parameter. */
        String param(String name) {
            return decodeParams(method.equals("POST") ? body : rawQuery).get(name);
        }
    }

    interface Handler {
        void handle(HttpExchange ex, Request req) throws IOException;
    }

    private final HttpServer server;
    private final Map<String, Handler> handlers = new ConcurrentHashMap<>();
    final List<Request> requests = Collections.synchronizedList(new ArrayList<>());

    LocalHttpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            try {
                final Map<String, String> headers = new LinkedHashMap<>();
                ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.get(0)));
                final String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                final Request req = new Request(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                        ex.getRequestURI().getRawQuery(), headers, body);
                requests.add(req);
                final Handler h = handlers.get(req.path);
                if (h == null) {
                    send(ex, 404, "text/plain", "no handler for " + req.path);
                } else {
                    h.handle(ex, req);
                }
            } catch (IOException ignored) {
                // a handler may abort the connection on purpose
            } finally {
                ex.close();
            }
        });
        // one thread per exchange: a deliberately slow handler must not block later requests
        executor = java.util.concurrent.Executors.newCachedThreadPool(r -> {
            final Thread t = new Thread(r, "local-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.start();
    }

    private final java.util.concurrent.ExecutorService executor;

    void on(String path, Handler handler) {
        handlers.put(path, handler);
    }

    /** Base URL using the numeric loopback address. */
    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    /** Same server, but a different host name ("localhost"): for cross-host redirect tests. */
    String otherHostUrl(String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }

    List<Request> requestsTo(String path) {
        final List<Request> out = new ArrayList<>();
        synchronized (requests) {
            for (Request r : requests) {
                if (r.path.equals(path)) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    static void send(HttpExchange ex, int code, String contentType, String body) throws IOException {
        send(ex, code, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    static void send(HttpExchange ex, int code, String contentType, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        }
    }

    static Map<String, String> decodeParams(String s) {
        final Map<String, String> m = new LinkedHashMap<>();
        if (s == null || s.isEmpty()) {
            return m;
        }
        for (String kv : s.split("&")) {
            final int eq = kv.indexOf('=');
            final String k = URLDecoder.decode(eq < 0 ? kv : kv.substring(0, eq), StandardCharsets.UTF_8);
            final String v = eq < 0 ? "" : URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
            m.put(k, v);
        }
        return m;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();     // interrupts handlers still sleeping
    }
}

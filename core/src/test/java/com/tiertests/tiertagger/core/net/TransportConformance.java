package com.tiertests.tiertagger.core.net;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Behaviour every {@link HttpTransport} must give {@link Http}: gzip and deflate bodies, 404 bodies, ETag/304,
 * HEAD, 429 pauses. Plain checks (no JUnit) so the Java 11+ transports outside core can run it too.
 */
public final class TransportConformance {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private TransportConformance() {
    }

    /** Runs every check against a local server; throws {@link AssertionError} on the first failure. */
    public static void run(HttpTransport transport) throws Exception {
        final AtomicInteger etagHits = new AtomicInteger();
        final AtomicInteger headHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gzip", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                GZIPOutputStream gz = new GZIPOutputStream(buf);
                gz.write("{\"ok\":true}".getBytes(UTF_8));
                gz.close();
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                send(exchange, 200, buf.toByteArray());
            }
        });
        server.createContext("/deflate", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                DeflaterOutputStream df = new DeflaterOutputStream(buf);
                df.write("{\"deflated\":1}".getBytes(UTF_8));
                df.close();
                exchange.getResponseHeaders().set("Content-Encoding", "deflate");
                send(exchange, 200, buf.toByteArray());
            }
        });
        server.createContext("/missing", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                GZIPOutputStream gz = new GZIPOutputStream(buf);
                gz.write("{\"success\":false,\"message\":\"User not found\"}".getBytes(UTF_8));
                gz.close();
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                send(exchange, 404, buf.toByteArray());
            }
        });
        server.createContext("/etag", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                etagHits.incrementAndGet();
                if ("\"v1\"".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                    return;
                }
                exchange.getResponseHeaders().set("ETag", "\"v1\"");
                send(exchange, 200, "{\"modes\":[\"sword\"]}".getBytes(UTF_8));
            }
        });
        server.createContext("/head", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                headHits.incrementAndGet();
                check("HEAD".equals(exchange.getRequestMethod()), "expected a HEAD request");
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            }
        });
        server.createContext("/limit", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                exchange.getResponseHeaders().set("Retry-After", "30");
                send(exchange, 429, "too many".getBytes(UTF_8));
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Http http = new Http("TierTagger-Test");
            http.setTransport(transport);
            check(http.transport() == transport, "transport override");

            Http.Response gz = http.get(base + "/gzip");
            check(gz.ok() && "{\"ok\":true}".equals(gz.body()), "gzip body: " + gz.body());

            Http.Response df = http.get(base + "/deflate");
            check(df.ok() && "{\"deflated\":1}".equals(df.body()), "deflate body: " + df.body());

            Http.Response missing = http.get(base + "/missing");
            check(missing.notFound(), "404 status: " + missing.code());
            check("{\"success\":false,\"message\":\"User not found\"}".equals(missing.body()), "404 body: " + missing.body());

            Http.Response first = http.getConditional(base + "/etag");
            check(first.ok() && !first.notModified(), "first etag request");
            Http.Response second = http.getConditional(base + "/etag");
            check(second.ok() && second.notModified() && "{\"modes\":[\"sword\"]}".equals(second.body()), "304 reuse");
            check(etagHits.get() == 2, "etag hits " + etagHits.get());

            Http.Response head = http.head(base + "/head");
            check(head.ok() && head.body().isEmpty() && headHits.get() == 1, "HEAD");

            try {
                http.get(base + "/limit");
                throw new AssertionError("429 must throw");
            } catch (Http.RateLimitedException expected) {
                // paused now
            }
            check(http.isPaused("127.0.0.1"), "429 pauses the host");
            long start = System.currentTimeMillis();
            try {
                http.get(base + "/gzip");
                throw new AssertionError("paused host must fast-fail");
            } catch (Http.RateLimitedException expected) {
                check(System.currentTimeMillis() - start < 500L, "fast-fail took too long");
            }
        } finally {
            server.stop(0);
        }
    }

    private static void send(HttpExchange exchange, int code, byte[] bytes) throws IOException {
        exchange.sendResponseHeaders(code, bytes.length);
        OutputStream os = exchange.getResponseBody();
        os.write(bytes);
        os.close();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

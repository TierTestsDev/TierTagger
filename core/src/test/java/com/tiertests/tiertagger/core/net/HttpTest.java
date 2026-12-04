package com.tiertests.tiertagger.core.net;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpTest {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    @Test
    void parsesRetryAfterSecondsAndHttpDates() {
        assertEquals(15_000L, Http.retryAfterMillis("15"));
        assertEquals(1_000L, Http.retryAfterMillis("0"));
        assertEquals(300_000L, Http.retryAfterMillis("999"));
        assertEquals(30_000L, Http.retryAfterMillis(null));
        assertEquals(30_000L, Http.retryAfterMillis("garbage"));

        String futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(20));
        long parsed = Http.retryAfterMillis(futureDate);
        assertTrue(parsed >= 15_000L && parsed <= 25_000L, "Expected ~20s, got " + parsed);
    }

    @Test
    void supportsGzipDeflateEtagAndFastFail429() throws Exception {
        final AtomicInteger etagHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gzip", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                GZIPOutputStream gz = new GZIPOutputStream(buf);
                gz.write("{\"ok\":true}".getBytes(UTF_8));
                gz.close();
                byte[] bytes = buf.toByteArray();
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                exchange.sendResponseHeaders(200, bytes.length);
                OutputStream os = exchange.getResponseBody();
                os.write(bytes);
                os.close();
            }
        });
        server.createContext("/deflate", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                DeflaterOutputStream df = new DeflaterOutputStream(buf);
                df.write("{\"deflated\":1}".getBytes(UTF_8));
                df.close();
                byte[] bytes = buf.toByteArray();
                exchange.getResponseHeaders().set("Content-Encoding", "deflate");
                exchange.sendResponseHeaders(200, bytes.length);
                OutputStream os = exchange.getResponseBody();
                os.write(bytes);
                os.close();
            }
        });
        server.createContext("/etag", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                etagHits.incrementAndGet();
                String inm = exchange.getRequestHeaders().getFirst("If-None-Match");
                if ("\"v1\"".equals(inm)) {
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                    return;
                }
                byte[] bytes = "{\"modes\":[\"sword\"]}".getBytes(UTF_8);
                exchange.getResponseHeaders().set("ETag", "\"v1\"");
                exchange.sendResponseHeaders(200, bytes.length);
                OutputStream os = exchange.getResponseBody();
                os.write(bytes);
                os.close();
            }
        });
        server.createContext("/limit", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] bytes = "too many".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Retry-After", "30");
                exchange.sendResponseHeaders(429, bytes.length);
                OutputStream os = exchange.getResponseBody();
                os.write(bytes);
                os.close();
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String base = "http://127.0.0.1:" + port;
            Http http = new Http("TierTagger-Test");

            Http.Response gz = http.get(base + "/gzip");
            assertTrue(gz.ok());
            assertEquals("{\"ok\":true}", gz.body());

            Http.Response df = http.get(base + "/deflate");
            assertTrue(df.ok());
            assertEquals("{\"deflated\":1}", df.body());

            Http.Response first = http.getConditional(base + "/etag");
            assertTrue(first.ok());
            assertFalse(first.notModified());
            assertEquals("{\"modes\":[\"sword\"]}", first.body());

            Http.Response second = http.getConditional(base + "/etag");
            assertTrue(second.ok());
            assertTrue(second.notModified());
            assertEquals("{\"modes\":[\"sword\"]}", second.body());
            assertEquals(2, etagHits.get());

            // 429 triggers pause; subsequent call must fast-fail immediately rather than sleeping 30s
            assertThrows(Http.RateLimitedException.class, () -> http.get(base + "/limit"));
            assertTrue(http.isPaused("127.0.0.1"));
            long start = System.currentTimeMillis();
            assertThrows(Http.RateLimitedException.class, () -> http.get(base + "/gzip"));
            long elapsed = System.currentTimeMillis() - start;
            assertTrue(elapsed < 500L, "Rate-limited host must fast-fail, waited " + elapsed + "ms");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void urlConnectionTransportPassesConformance() throws Exception {
        TransportConformance.run(UrlConnectionTransport.INSTANCE);
    }

    @Test
    void defaultTransportIsUrlConnectionAndCanBeSwapped() {
        Http http = new Http("TierTagger-Test");
        assertTrue(http.transport() == UrlConnectionTransport.INSTANCE);
        HttpTransport custom = new HttpTransport() {
            @Override
            public Exchange execute(Request request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String name() {
                return "custom";
            }
        };
        try {
            Http.setDefaultTransport(custom);
            assertTrue(http.transport() == custom);
            http.setTransport(UrlConnectionTransport.INSTANCE);
            assertTrue(http.transport() == UrlConnectionTransport.INSTANCE);
        } finally {
            Http.setDefaultTransport(null);
        }
        assertTrue(Http.defaultTransport() == UrlConnectionTransport.INSTANCE);
    }
}

package com.tiertests.tiertagger.core.net;

import com.tiertests.tiertagger.core.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.Charset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Small blocking HTTP client shared by every request the mod makes.
 *
 * The wire layer is a pluggable {@link HttpTransport}: platforms on Java 11+ install a pooled HTTP/2 transport,
 * everything else uses {@link UrlConnectionTransport} and the JDK keep-alive cache. On top of that, responses are
 * requested compressed (gzip/deflate), conditional GETs support {@code ETag}/{@code If-None-Match}, and each host
 * is throttled with a token bucket. A 429 pauses requests to that host and fast-fails long waits so one
 * rate-limited list never stalls interactive lookups across other lists.
 */
public final class Http {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ETAG_ENTRIES = 64;
    private static final long MAX_PAUSE_WAIT_MS = 2000L;
    /** Opt-in request timing log ({@code -Dtiertagger.httptrace=true}) for diagnosing slow lookups. */
    private static final boolean TRACE = Boolean.getBoolean("tiertagger.httptrace");

    private static volatile HttpTransport defaultTransport = UrlConnectionTransport.INSTANCE;

    private final String userAgent;
    private final ConcurrentHashMap<String, HostLimiter> limiters = new ConcurrentHashMap<String, HostLimiter>();
    private final ConcurrentHashMap<String, CachedEntity> etags = new ConcurrentHashMap<String, CachedEntity>();
    private volatile HttpTransport transport;

    public Http(String userAgent) {
        this.userAgent = userAgent;
    }

    /**
     * Installs the transport every {@link Http} without its own override uses from now on. Platforms on Java 11+
     * call this before {@code TierTagger.start} to get pooled HTTP/2 connections; null restores the default.
     */
    public static void setDefaultTransport(HttpTransport transport) {
        defaultTransport = transport != null ? transport : UrlConnectionTransport.INSTANCE;
    }

    public static HttpTransport defaultTransport() {
        return defaultTransport;
    }

    /** Overrides the transport for this instance only; null falls back to {@link #defaultTransport()}. */
    public void setTransport(HttpTransport transport) {
        this.transport = transport;
    }

    /** The transport this instance currently sends requests with. */
    public HttpTransport transport() {
        HttpTransport own = transport;
        return own != null ? own : defaultTransport;
    }

    /** Sets the request budget for a host: a burst of {@code burst} requests, refilled at {@code perSecond}. */
    public void limit(String host, int burst, double perSecond) {
        limiters.put(host.toLowerCase(Locale.ROOT), new HostLimiter(burst, perSecond));
    }

    /** True when the host is currently paused due to a recent 429 response. */
    public boolean isPaused(String host) {
        return pauseRemainingMs(host) > 0;
    }

    /** Milliseconds remaining on a host's 429 pause, or 0 if not paused. */
    public long pauseRemainingMs(String host) {
        if (host == null) return 0;
        HostLimiter limiter = limiters.get(host.toLowerCase(Locale.ROOT));
        return limiter == null ? 0 : limiter.pauseRemainingMs();
    }

    /** Plain GET request. */
    public Response get(String url) throws IOException {
        return execute("GET", url, false);
    }

    /**
     * Conditional GET using {@code ETag}/{@code If-None-Match}. When the server replies {@code 304 Not Modified},
     * returns the cached body with status 200 and {@link Response#notModified()} set to true.
     */
    public Response getConditional(String url) throws IOException {
        return execute("GET", url, true);
    }

    /** HEAD request: opens (or reuses) a pooled connection to the host for the cost of the headers. */
    public Response head(String url) throws IOException {
        return execute("HEAD", url, false);
    }

    private Response execute(String method, String url, boolean conditional) throws IOException {
        if (!TRACE) return execute0(method, url, conditional);
        long start = System.nanoTime();
        try {
            Response response = execute0(method, url, conditional);
            trace(start, method, String.valueOf(response.code()), url);
            return response;
        } catch (IOException e) {
            trace(start, method, "ERR " + e, url);
            throw e;
        }
    }

    private void trace(long startNanos, String method, String outcome, String url) {
        Log.info(String.format(Locale.ROOT, "[http] %s %s %5dms %s %s %s", transport().name(),
                Thread.currentThread().getName(), (System.nanoTime() - startNanos) / 1_000_000L, outcome, method, url));
    }

    private Response execute0(String method, String url, boolean conditional) throws IOException {
        String host = new URL(url).getHost();
        HostLimiter limiter = limiter(host);
        limiter.acquire(host);

        CachedEntity cached = conditional ? etags.get(url) : null;
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", userAgent);
        headers.put("Accept", "application/json");
        headers.put("Accept-Encoding", "gzip, deflate");
        if (cached != null && cached.etag != null) {
            headers.put("If-None-Match", cached.etag);
        }

        HttpTransport.Exchange exchange = transport().execute(
                new HttpTransport.Request(method, url, headers, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS));
        try {
            int code = exchange.code();
            if (code == 429) {
                limiter.pause(retryAfterMillis(exchange.header("Retry-After")));
            }

            if (code == 304) {
                if (cached != null) {
                    return new Response(200, cached.body, true);
                }
                return new Response(304, "", true);
            }

            String body = "HEAD".equals(method) ? ""
                    : read(exchange.body(), exchange.header("Content-Encoding"), exchange.contentLength());

            if (code == 429) throw new RateLimitedException(host);

            if (conditional && code >= 200 && code < 300) {
                String etag = exchange.header("ETag");
                if (etag != null && !etag.trim().isEmpty()) {
                    if (etags.size() >= MAX_ETAG_ENTRIES) etags.clear();
                    etags.put(url, new CachedEntity(etag.trim(), body));
                }
            }
            return new Response(code, body, false);
        } finally {
            exchange.close();
        }
    }

    private HostLimiter limiter(String host) {
        String key = host.toLowerCase(Locale.ROOT);
        HostLimiter limiter = limiters.get(key);
        if (limiter == null) {
            limiter = new HostLimiter(10, 5);
            HostLimiter existing = limiters.putIfAbsent(key, limiter);
            if (existing != null) limiter = existing;
        }
        return limiter;
    }

    static long retryAfterMillis(String header) {
        if (header != null) {
            String trimmed = header.trim();
            if (!trimmed.isEmpty()) {
                try {
                    long seconds = Long.parseLong(trimmed);
                    return Math.max(1L, Math.min(300L, seconds)) * 1000L;
                } catch (NumberFormatException ignored) {
                }
                try {
                    long targetMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toInstant().toEpochMilli();
                    long delta = targetMs - System.currentTimeMillis();
                    return Math.max(1000L, Math.min(300_000L, delta));
                } catch (DateTimeParseException ignored) {
                }
            }
        }
        return 30_000L;
    }

    private static String read(InputStream stream, String encoding, long contentLength) throws IOException {
        if (stream == null) return "";
        if (contentLength > MAX_BODY_BYTES) {
            stream.close();
            throw new IOException("Response too large");
        }
        InputStream in = null;
        try {
            in = wrapEncoding(stream, encoding);
            int initialSize = contentLength > 0 ? (int) Math.max(256L, Math.min(contentLength, 65536L)) : 4096;
            DirectByteArrayOutputStream out = new DirectByteArrayOutputStream(initialSize);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > MAX_BODY_BYTES) throw new IOException("Response too large");
            }
            return out.toUtf8String();
        } finally {
            if (in != null) in.close();
            else stream.close();
        }
    }

    private static InputStream wrapEncoding(InputStream stream, String encoding) throws IOException {
        if (encoding == null || encoding.isEmpty()) return stream;
        String lower = encoding.trim().toLowerCase(Locale.ROOT);
        if ("gzip".equals(lower)) return new GZIPInputStream(stream, 8192);
        if ("deflate".equals(lower)) return new InflaterInputStream(stream);
        return stream;
    }

    /** Avoids allocating and copying a second byte[] when decoding UTF-8 response bodies. */
    private static final class DirectByteArrayOutputStream extends ByteArrayOutputStream {
        DirectByteArrayOutputStream(int size) {
            super(size);
        }

        String toUtf8String() {
            return count == 0 ? "" : new String(buf, 0, count, UTF_8);
        }
    }

    private static final class CachedEntity {
        final String etag;
        final String body;

        CachedEntity(String etag, String body) {
            this.etag = etag;
            this.body = body;
        }
    }

    public static final class Response {
        private final int code;
        private final String body;
        private final boolean notModified;

        Response(int code, String body) {
            this(code, body, false);
        }

        Response(int code, String body, boolean notModified) {
            this.code = code;
            this.body = body;
            this.notModified = notModified;
        }

        public int code() {
            return code;
        }

        public String body() {
            return body;
        }

        public boolean ok() {
            return code >= 200 && code < 300;
        }

        public boolean notFound() {
            return code == 404 || code == 422;
        }

        public boolean notModified() {
            return notModified;
        }
    }

    public static final class RateLimitedException extends IOException {
        RateLimitedException(String host) {
            super("Rate limited by " + host);
        }
    }

    private static final class HostLimiter {
        private final double capacity;
        private final double refillPerMilli;
        private double tokens;
        private long lastRefill = System.currentTimeMillis();
        private long pausedUntil;

        HostLimiter(int burst, double perSecond) {
            this.capacity = burst;
            this.refillPerMilli = perSecond / 1000.0;
            this.tokens = burst;
        }

        void acquire(String host) throws IOException {
            long wait;
            synchronized (this) {
                long now = System.currentTimeMillis();
                long pauseLeft = pausedUntil - now;
                if (pauseLeft > MAX_PAUSE_WAIT_MS) {
                    throw new RateLimitedException(host);
                }
                tokens = Math.min(capacity, tokens + (now - lastRefill) * refillPerMilli);
                lastRefill = now;
                tokens -= 1;
                wait = Math.max(pauseLeft, tokens >= 0 ? 0 : (long) Math.ceil(-tokens / refillPerMilli));
            }
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while waiting for rate limit");
                }
            }
        }

        synchronized void pause(long millis) {
            pausedUntil = Math.max(pausedUntil, System.currentTimeMillis() + millis);
        }

        synchronized long pauseRemainingMs() {
            return Math.max(0L, pausedUntil - System.currentTimeMillis());
        }
    }
}

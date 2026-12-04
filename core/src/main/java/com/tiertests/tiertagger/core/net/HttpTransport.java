package com.tiertests.tiertagger.core.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The wire layer under {@link Http}: sends one request and hands back the raw response.
 *
 * {@link Http} keeps everything else (rate limits, 429 pauses, ETags, gzip/deflate decoding, body size limits),
 * so a transport only moves bytes. The default is {@link UrlConnectionTransport}, which works on Java 8;
 * newer platforms can install a pooled HTTP/2 transport with {@link Http#setDefaultTransport}.
 */
public interface HttpTransport {
    /** Sends the request and returns once the status line and headers are in. Blocking. */
    Exchange execute(Request request) throws IOException;

    /** Short name for logs, e.g. "urlconnection" or "httpclient". */
    String name();

    /** One outgoing request. Header names are sent as given; never includes hop-by-hop headers. */
    final class Request {
        private final String method;
        private final String url;
        private final Map<String, String> headers;
        private final int connectTimeoutMs;
        private final int readTimeoutMs;

        public Request(String method, String url, Map<String, String> headers, int connectTimeoutMs, int readTimeoutMs) {
            this.method = method;
            this.url = url;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers));
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
        }

        /** "GET" or "HEAD". */
        public String method() {
            return method;
        }

        public String url() {
            return url;
        }

        public Map<String, String> headers() {
            return headers;
        }

        public int connectTimeoutMs() {
            return connectTimeoutMs;
        }

        /** Upper bound for waiting on the response once connected. */
        public int readTimeoutMs() {
            return readTimeoutMs;
        }
    }

    /**
     * A response whose headers have arrived. The body is still raw (possibly gzip/deflate encoded).
     * {@link #close()} must always be called and releases the connection back to the pool.
     */
    interface Exchange extends Closeable {
        int code();

        /** First value of a response header (case-insensitive name), or null. */
        String header(String name);

        /** Declared body length in bytes, or -1 when unknown. */
        long contentLength();

        /** Raw body bytes, also for error statuses such as 404. May be null when there is no body. */
        InputStream body() throws IOException;

        /** Releases the connection; never throws. Safe to call more than once. */
        @Override
        void close();
    }
}

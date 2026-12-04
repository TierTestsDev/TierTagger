package com.tiertests.tiertagger.core.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * {@link HttpTransport} on {@link HttpURLConnection}. Works on every Java version the mod supports.
 * Streams are always drained and closed (never disconnected) so the JDK keep-alive cache can reuse sockets.
 */
public final class UrlConnectionTransport implements HttpTransport {
    public static final UrlConnectionTransport INSTANCE = new UrlConnectionTransport();

    private UrlConnectionTransport() {
    }

    @Override
    public String name() {
        return "urlconnection";
    }

    @Override
    public Exchange execute(Request request) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(request.url()).openConnection();
        connection.setRequestMethod(request.method());
        connection.setConnectTimeout(request.connectTimeoutMs());
        connection.setReadTimeout(request.readTimeoutMs());
        connection.setInstanceFollowRedirects(true);
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            connection.setRequestProperty(header.getKey(), header.getValue());
        }
        connection.setRequestProperty("Connection", "keep-alive");
        int code = connection.getResponseCode();
        return new UrlExchange(connection, code, "HEAD".equals(request.method()));
    }

    private static final class UrlExchange implements Exchange {
        private final HttpURLConnection connection;
        private final int code;
        private final boolean head;
        private InputStream stream;
        private boolean opened;
        private boolean closed;

        UrlExchange(HttpURLConnection connection, int code, boolean head) {
            this.connection = connection;
            this.code = code;
            this.head = head;
        }

        @Override
        public int code() {
            return code;
        }

        @Override
        public String header(String name) {
            return connection.getHeaderField(name);
        }

        @Override
        public long contentLength() {
            return connection.getContentLength();
        }

        @Override
        public synchronized InputStream body() throws IOException {
            if (opened) return stream;
            opened = true;
            if (head) return null;
            if (code >= 400) {
                stream = connection.getErrorStream();
                return stream;
            }
            try {
                stream = connection.getInputStream();
            } catch (IOException e) {
                stream = connection.getErrorStream();
                if (stream == null) throw e;
            }
            return stream;
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            InputStream in = stream;
            if (!opened) {
                try {
                    in = body();
                } catch (IOException ignored) {
                    in = null;
                }
            }
            drainQuietly(in);
        }
    }

    static void drainQuietly(InputStream stream) {
        if (stream == null) return;
        try {
            byte[] skip = new byte[1024];
            while (stream.read(skip) != -1) {
                // drain so the JDK can reuse the keep-alive socket
            }
        } catch (IOException ignored) {
        } finally {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
    }
}

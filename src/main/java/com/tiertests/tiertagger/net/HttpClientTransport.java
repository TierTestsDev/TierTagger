package com.tiertests.tiertagger.net;

import com.tiertests.tiertagger.core.net.HttpTransport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link HttpTransport} on {@link HttpClient}: one shared client, HTTP/2 preferred (every tier list is behind
 * Cloudflare, so all requests to a host multiplex over one TLS connection), and long-lived pooled connections so
 * a search a minute after startup does not pay a fresh TLS handshake per host.
 *
 * Bodies are returned raw; {@code Http} decodes gzip/deflate and enforces its own size limit.
 */
public final class HttpClientTransport implements HttpTransport {
    /** Idle seconds before the JDK closes a pooled connection (it defaults to 30 on recent JDKs). */
    private static final String KEEP_ALIVE_SECONDS = "300";
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024 + 1;
    private static final Set<String> RESTRICTED = Set.of("connection", "content-length", "expect", "host", "upgrade");

    private final HttpClient client;

    private HttpClientTransport(HttpClient client) {
        this.client = client;
    }

    /** Builds the shared client. The keep-alive properties only apply if nothing created an HttpClient before. */
    public static HttpClientTransport create() {
        setIfAbsent("jdk.httpclient.keepalive.timeout", KEEP_ALIVE_SECONDS);
        setIfAbsent("jdk.httpclient.keepalive.timeout.h2", KEEP_ALIVE_SECONDS);
        AtomicInteger count = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "TierTagger-Http-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .executor(executor)
                .build();
        return new HttpClientTransport(client);
    }

    private static void setIfAbsent(String key, String value) {
        try {
            if (System.getProperty(key) == null) System.setProperty(key, value);
        } catch (SecurityException ignored) {
        }
    }

    @Override
    public String name() {
        return "httpclient";
    }

    @Override
    public Exchange execute(Request request) throws IOException {
        long deadlineMs = (long) request.connectTimeoutMs() + request.readTimeoutMs();
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder(URI.create(request.url())).timeout(Duration.ofMillis(deadlineMs));
        } catch (IllegalArgumentException e) {
            throw new IOException("Bad URL: " + request.url(), e);
        }
        if ("HEAD".equals(request.method())) builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
        else builder.GET();
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            if (!RESTRICTED.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                builder.header(header.getKey(), header.getValue());
            }
        }

        CompletableFuture<HttpResponse<byte[]>> future =
                client.sendAsync(builder.build(), info -> new LimitedBytes(MAX_BODY_BYTES));
        HttpResponse<byte[]> response;
        try {
            // Bounds the whole exchange including the body, like a read timeout does for HttpURLConnection.
            response = future.get(deadlineMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new HttpTimeoutException("Request timed out: " + request.url());
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted: " + request.url());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException(cause != null ? cause.toString() : "Request failed", cause);
        }
        return new ClientExchange(response);
    }

    private static final class ClientExchange implements Exchange {
        private final HttpResponse<byte[]> response;

        ClientExchange(HttpResponse<byte[]> response) {
            this.response = response;
        }

        @Override
        public int code() {
            return response.statusCode();
        }

        @Override
        public String header(String name) {
            return response.headers().firstValue(name).orElse(null);
        }

        @Override
        public long contentLength() {
            return response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        }

        @Override
        public InputStream body() {
            byte[] body = response.body();
            // No body (204, empty 404): null, like HttpURLConnection, so a gzip header on it is not decoded.
            return body == null || body.length == 0 ? null : new ByteArrayInputStream(body);
        }

        @Override
        public void close() {
            // The body is already fully read, so the connection is back in the pool.
        }
    }

    /** Collects the body into memory, failing fast once it passes the size cap. */
    private static final class LimitedBytes implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        private final int max;
        private Flow.Subscription subscription;

        LimitedBytes(int max) {
            this.max = max;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (result.isDone()) return;
            for (ByteBuffer item : items) {
                int remaining = item.remaining();
                if (out.size() + remaining > max) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("Response too large"));
                    return;
                }
                if (item.hasArray()) {
                    out.write(item.array(), item.arrayOffset() + item.position(), remaining);
                    item.position(item.limit());
                } else {
                    byte[] chunk = new byte[remaining];
                    item.get(chunk);
                    out.write(chunk, 0, remaining);
                }
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(out.toByteArray());
        }
    }
}

package io.eventreplay.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** An explicitly configured, direct loopback HTTP/1.1 POST transport. */
public final class HttpEventTransport implements EventTransport, AutoCloseable {
    private static final int MAX_REQUEST_BYTES = 1_048_576;
    private final URI endpoint;
    private final ExecutionOptions options;
    private final HttpClient client;
    private final ObjectWriter writer = JsonSupport.newMapper().writerFor(Event.class);

    public HttpEventTransport(URI endpoint, ExecutionOptions options) {
        this.endpoint = validateEndpoint(endpoint);
        this.options = Objects.requireNonNull(options, "options is required");
        rejectUnsafeRetries();
        client = HttpClient.newBuilder().connectTimeout(options.connectionTimeout())
                .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(ProxySelector.of(null)).build();
    }

    @Override
    public URI endpoint() { return endpoint; }

    @Override
    public TransportResult send(Event event, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(event, "event is required");
        Objects.requireNonNull(timeout, "timeout is required");
        rejectUnsafeRetries();
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("interrupted before transmission");
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(options.requestTimeout()) > 0) {
            throw new IllegalArgumentException("attempt timeout must be positive and at most requestTimeout");
        }
        long start = System.nanoTime();
        byte[] bytes;
        try {
            bytes = writer.writeValueAsBytes(event);
        } catch (JsonProcessingException exception) {
            return failure(DeliveryOutcome.TRANSPORT_FAILURE, null, "serialisation failed: " + exception.getOriginalMessage());
        }
        if (bytes.length > MAX_REQUEST_BYTES) {
            return failure(DeliveryOutcome.TRANSPORT_FAILURE, null, "request exceeds 1 MiB; no request was sent");
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("interrupted before transmission");
        long remaining = timeout.toNanos() - (System.nanoTime() - start);
        if (remaining <= 0) return failure(DeliveryOutcome.TIMED_OUT, null, "request budget expired before transmission");
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(remaining))
                .header("Content-Type", "application/json; charset=UTF-8").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        var status = new AtomicInteger();
        var subscriber = new AtomicReference<LimitedBody>();
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request, info -> {
            status.set(info.statusCode());
            var body = new LimitedBody(options.maxResponseBytes());
            subscriber.set(body);
            return body;
        });
        try {
            remaining = timeout.toNanos() - (System.nanoTime() - start);
            if (remaining <= 0) throw new TimeoutException();
            var response = pending.get(remaining, TimeUnit.NANOSECONDS);
            int code = response.statusCode();
            return new TransportResult(code >= 200 && code < 300 ? DeliveryOutcome.SUCCESS : DeliveryOutcome.HTTP_REJECTED,
                    code, new String(response.body(), StandardCharsets.UTF_8),
                    code >= 200 && code < 300 ? null : "HTTP status " + code);
        } catch (TimeoutException exception) {
            cancel(pending, subscriber.get());
            return failure(DeliveryOutcome.TIMED_OUT, knownStatus(status), "request timed out; application effect may be unknown");
        } catch (InterruptedException exception) {
            cancel(pending, subscriber.get());
            throw exception;
        } catch (ExecutionException exception) {
            cancel(pending, subscriber.get());
            Throwable cause = exception.getCause();
            return failure(cause instanceof HttpTimeoutException ? DeliveryOutcome.TIMED_OUT : DeliveryOutcome.TRANSPORT_FAILURE,
                    knownStatus(status), cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
        try {
            client.awaitTermination(Duration.ofSeconds(1));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static URI validateEndpoint(URI uri) {
        Objects.requireNonNull(uri, "endpoint is required");
        if (!"http".equals(uri.getScheme()) || !("127.0.0.1".equals(uri.getHost()) || "[::1]".equals(uri.getHost()))
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPath() == null || !uri.getPath().startsWith("/")) {
            throw new IllegalArgumentException("configure an explicit local test endpoint: http://127.0.0.1:<port>/<path> or http://[::1]:<port>/<path>");
        }
        return uri;
    }

    private static void rejectUnsafeRetries() {
        String setting = System.getProperty("jdk.httpclient.enableAllMethodRetry");
        if (setting != null && (setting.isEmpty() || Boolean.parseBoolean(setting))) {
            throw new IllegalArgumentException("jdk.httpclient.enableAllMethodRetry must remain absent or false");
        }
    }

    private static Integer knownStatus(AtomicInteger status) { return status.get() == 0 ? null : status.get(); }

    private static TransportResult failure(DeliveryOutcome outcome, Integer status, String message) {
        return new TransportResult(outcome, status, "", concise(message));
    }

    static String concise(String message) {
        String text = message == null ? "transport failed" : message.replaceAll("[\\r\\n]+", " ");
        return text.length() <= 512 ? text : text.substring(0, 509) + "...";
    }

    private static void cancel(CompletableFuture<?> pending, LimitedBody body) {
        pending.cancel(true);
        if (body != null) body.cancel();
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private volatile Flow.Subscription subscription;

        private LimitedBody(int limit) { this.limit = limit; }
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            if (result.isDone()) value.cancel();
            else value.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            if (result.isDone()) return;
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > limit - bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("response exceeds " + limit + " bytes"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
        private void cancel() {
            if (subscription != null) subscription.cancel();
            result.cancel(false);
        }
    }
}

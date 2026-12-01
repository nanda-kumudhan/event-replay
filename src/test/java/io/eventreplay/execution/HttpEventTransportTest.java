package io.eventreplay.execution;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.generation.DeliveryOccurrence;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.scenario.MutationConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HttpEventTransportTest {
    private HttpServer server;
    private final List<CountDownLatch> gates = new ArrayList<>();
    private java.util.concurrent.ExecutorService workers;
    private static final Event EVENT = OrderEventsExample.events().getLast();
    private static final ExecutionOptions OPTIONS = ExecutionOptions.defaults();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        workers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(workers);
        server.start();
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        gates.forEach(CountDownLatch::countDown);
        server.stop(0);
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void serialisesExactEventDataAndSendsIntentionalDuplicatesSeparately() throws Exception {
        var received = new java.util.concurrent.CopyOnWriteArrayList<Event>();
        var contentType = new AtomicReference<String>();
        server.createContext("/events", exchange -> {
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            received.add(JsonSupport.newMapper().readValue(exchange.getRequestBody().readAllBytes(), Event.class));
            respond(exchange, 200, "{\"duplicate\":false}");
        });
        Event precise = new Event(EVENT.eventId(), EVENT.type(), Instant.parse("2026-01-01T12:00:00.123456789Z"),
                Map.of("amount", new java.math.BigDecimal("9007199254740993.01"),
                        "nested", List.of(Map.of("fictional", true))));
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            assertEquals(DeliveryOutcome.SUCCESS, transport.send(precise, OPTIONS.requestTimeout()).outcome());
            assertEquals(DeliveryOutcome.SUCCESS, transport.send(precise, OPTIONS.requestTimeout()).outcome());
        }
        assertEquals(List.of(precise, precise), received);
        assertEquals("application/json; charset=UTF-8", contentType.get());
    }

    @Test
    void executorDeliversSavedPlanOverHttpAndContinuesAfterKnownRejection() throws Exception {
        var received = new java.util.concurrent.CopyOnWriteArrayList<Event>();
        server.createContext("/events", exchange -> {
            received.add(JsonSupport.newMapper().readValue(exchange.getRequestBody().readAllBytes(), Event.class));
            respond(exchange, received.size() == 2 ? 409 : 200, "fictional response");
        });
        var source = OrderEventsExample.events();
        var plan = new ExecutionPlan("http test", 42, "saved-version", new MutationConfig(false, 1, 0), source,
                List.of(new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 0),
                        new DeliveryOccurrence(2, 1, 1, 0)), List.of("payments.no-double-capture"));
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            var report = new PlanExecutor().execute(plan, transport, OPTIONS);
            assertEquals(ExecutionReport.Status.COMPLETED, report.status());
            assertEquals(List.of(200, 409, 200), report.deliveries().stream().map(DeliveryResult::httpStatus).toList());
            assertEquals(List.of(source.get(0), source.get(1), source.get(1)), received);
            assertTrue(report.elapsedNanos() > 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 409, 422, 500})
    void reportsHttpRejectionsWithTheirStatusAndBody(int status) throws Exception {
        server.createContext("/events", exchange -> respond(exchange, status, "fictional rejection"));
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            var result = transport.send(EVENT, OPTIONS.requestTimeout());
            assertEquals(DeliveryOutcome.HTTP_REJECTED, result.outcome());
            assertEquals(status, result.httpStatus());
            assertEquals("fictional rejection", result.responseBody());
        }
    }

    @Test
    void doesNotFollowRedirects() throws Exception {
        var followed = new AtomicInteger();
        server.createContext("/other", exchange -> { followed.incrementAndGet(); respond(exchange, 200, "bad"); });
        server.createContext("/events", exchange -> {
            exchange.getResponseHeaders().add("Location", endpoint().resolve("/other").toString());
            respond(exchange, 307, "redirect refused");
        });
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            assertEquals(307, transport.send(EVENT, OPTIONS.requestTimeout()).httpStatus());
        }
        assertEquals(0, followed.get());
    }

    @Test
    void boundsChunkedResponsesWithoutTrustingContentLength() throws Exception {
        server.createContext("/events", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write("1234".getBytes(StandardCharsets.UTF_8));
                output.flush();
                output.write("56789".getBytes(StandardCharsets.UTF_8));
            }
        });
        var small = new ExecutionOptions(OPTIONS.connectionTimeout(), OPTIONS.requestTimeout(), OPTIONS.overallTimeout(), 8, 100);
        try (var transport = new HttpEventTransport(endpoint(), small)) {
            var result = transport.send(EVENT, small.requestTimeout());
            assertEquals(DeliveryOutcome.TRANSPORT_FAILURE, result.outcome());
            assertEquals(200, result.httpStatus());
            assertEquals("", result.responseBody());
            assertTrue(result.error().contains("exceeds 8 bytes"), result.error());
        }
    }

    @Test
    void permitsAResponseExactlyAtTheLimit() throws Exception {
        server.createContext("/events", exchange -> respond(exchange, 200, "12345678"));
        var small = new ExecutionOptions(OPTIONS.connectionTimeout(), OPTIONS.requestTimeout(), OPTIONS.overallTimeout(), 8, 100);
        try (var transport = new HttpEventTransport(endpoint(), small)) {
            assertEquals("12345678", transport.send(EVENT, small.requestTimeout()).responseBody());
        }
    }

    @Test
    void requestTimeoutCoversAnUnfinishedResponseBody() throws Exception {
        CountDownLatch gate = gate();
        server.createContext("/events", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write('a');
                output.flush();
                awaitGate(gate);
            }
        });
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            var result = transport.send(EVENT, Duration.ofSeconds(1));
            assertEquals(DeliveryOutcome.TIMED_OUT, result.outcome());
            assertTrue(result.error().contains("timed out"), result.error());
        }
    }

    @Test
    void anUncertainDisconnectIsNotRetried() throws Exception {
        var requests = new AtomicInteger();
        server.createContext("/events", exchange -> {
            exchange.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            exchange.close();
        });
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            assertEquals(DeliveryOutcome.TRANSPORT_FAILURE, transport.send(EVENT, OPTIONS.requestTimeout()).outcome());
        }
        assertEquals(1, requests.get());
    }

    @Test
    void interruptionCancelsTheInFlightRequest() throws Exception {
        CountDownLatch entered = gate();
        CountDownLatch release = gate();
        server.createContext("/events", exchange -> {
            exchange.getRequestBody().readAllBytes();
            entered.countDown();
            awaitGate(release);
            exchange.close();
        });
        var failure = new AtomicReference<Throwable>();
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            Thread caller = Thread.ofPlatform().start(() -> {
                try { transport.send(EVENT, OPTIONS.requestTimeout()); }
                catch (Throwable exception) { failure.set(exception); }
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                caller.interrupt();
                caller.join(3000);
                assertFalse(caller.isAlive());
                assertInstanceOf(InterruptedException.class, failure.get());
            } finally {
                release.countDown();
                caller.interrupt();
                caller.join(3000);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com:8080/events", "http://localhost:8080/events", "http://127.0.0.2:8080/events",
            "http://127.0.0.1/events", "http://127.0.0.1:0/events", "http://user@127.0.0.1:8080/events",
            "http://127.0.0.1:8080/events?target=other", "http://127.0.0.1:8080/events#fragment", "file:///tmp/events"})
    void rejectsEndpointsOutsideExplicitLoopbackConfiguration(String endpoint) {
        assertThrows(IllegalArgumentException.class, () -> new HttpEventTransport(URI.create(endpoint), OPTIONS));
    }

    @Test
    void acceptsExplicitIpv6LoopbackConfiguration() {
        try (var transport = new HttpEventTransport(URI.create("http://[::1]:8080/events"), OPTIONS)) {
            assertEquals("[::1]", transport.endpoint().getHost());
        }
    }

    @Test
    void refusesAnUnsafeJvmPostRetrySetting() {
        String name = "jdk.httpclient.enableAllMethodRetry";
        String previous = System.getProperty(name);
        try {
            System.setProperty(name, "true");
            assertThrows(IllegalArgumentException.class, () -> new HttpEventTransport(endpoint(), OPTIONS));
        } finally {
            if (previous == null) System.clearProperty(name);
            else System.setProperty(name, previous);
        }
    }

    @Test
    void rejectsOversizedRequestsBeforeTransmission() throws Exception {
        var requests = new AtomicInteger();
        server.createContext("/events", exchange -> { requests.incrementAndGet(); respond(exchange, 200, "ok"); });
        Event huge = new Event(EVENT.eventId(), EVENT.type(), EVENT.timestamp(), Map.of("large", "x".repeat(1_048_576)));
        try (var transport = new HttpEventTransport(endpoint(), OPTIONS)) {
            assertEquals(DeliveryOutcome.TRANSPORT_FAILURE, transport.send(huge, OPTIONS.requestTimeout()).outcome());
        }
        assertEquals(0, requests.get());
    }

    @Test
    void validatesTimeoutAndExecutionLimits() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(2), 1, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ofDays(100), Duration.ofSeconds(1), Duration.ofSeconds(2), 1, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ofSeconds(1), Duration.ofSeconds(-1), Duration.ofSeconds(2), 1, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(Long.MAX_VALUE), 1, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2), 0, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2), 1, 10_001)));
    }

    private URI endpoint() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/events"); }
    private CountDownLatch gate() { var gate = new CountDownLatch(1); gates.add(gate); return gate; }
    private static void awaitGate(CountDownLatch gate) throws IOException {
        try { gate.await(); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new IOException(exception); }
    }
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }
}

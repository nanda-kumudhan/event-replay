package io.eventreplay.example.orders;

import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.execution.*;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.scenario.MutationConfig;
import io.eventreplay.scenario.Scenario;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.eventreplay.example.orders.OrderServiceState.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderServiceInspectorTest {
    private HttpServer server;
    private java.util.concurrent.ExecutorService workers;
    private final CountDownLatch gate = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int status = 200;
    private volatile String orderBody = "{\"orderId\":\"order-demo-001\",\"state\":\"PAID\",\"paymentId\":\"payment-demo-001\",\"currency\":\"GBP\",\"capturedAmount\":12.50}";
    private volatile String paymentBody = "{\"paymentId\":\"payment-demo-001\",\"orderId\":\"order-demo-001\",\"state\":\"CAPTURED\",\"currency\":\"GBP\",\"authorisedAmount\":12.50,\"capturedAmount\":12.50}";
    private volatile boolean hang;
    private volatile boolean disconnect;
    private volatile boolean absent;
    private volatile String lastPath;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        workers = Executors.newVirtualThreadPerTaskExecutor(); server.setExecutor(workers);
        server.createContext("/", exchange -> {
            requests.incrementAndGet(); lastPath = exchange.getRequestURI().getRawPath();
            if (!exchange.getRequestMethod().equals("GET")) { exchange.sendResponseHeaders(405, -1); exchange.close(); return; }
            if (disconnect) { exchange.close(); return; }
            boolean order = exchange.getRequestURI().getPath().startsWith("/orders/");
            String id = exchange.getRequestURI().getPath().substring(order ? 8 : 10);
            String body = absent ? JsonSupport.newMapper().writeValueAsString(Map.of("code", "NOT_FOUND", "message", (order ? "order" : "payment") + " not found: " + id))
                    : order ? orderBody : paymentBody;
            if (status == 307) exchange.getResponseHeaders().add("Location", origin().resolve("other").toString());
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(absent ? 404 : status, hang ? 0 : bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes); output.flush();
                if (hang) {
                    try { gate.await(); }
                    catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
                }
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        gate.countDown(); server.stop(0); workers.shutdownNow();
        assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void inspectsExactDecimalsReadOnlyAndFollowsLinksMissingFromScenario() throws Exception {
        orderBody = orderBody.replace("12.50", "9007199254740993.01");
        paymentBody = paymentBody.replace("12.50", "9007199254740993.01");
        var report = execution(List.of(OrderEventsExample.events().getFirst()), false, false);
        var state = inspect(report, InspectionOptions.defaults());
        assertEquals(new BigDecimal("9007199254740993.01"), state.payments().get("payment-demo-001").value().authorisedAmount());
        assertEquals(2, requests.get());
        assertEquals(InvariantStatus.PASS, new OrderInvariants.PaymentConsistency().evaluate(state).status());
    }

    @Test
    void validatedAbsencesPassOnlyWhenNoAcceptedEntitiesAreMissing() throws Exception {
        absent = true;
        var rejected = inspect(execution(OrderEventsExample.events(), true, false), InspectionOptions.defaults());
        assertEquals(Presence.ABSENT, rejected.orders().get("order-demo-001").presence());
        assertEquals(InvariantStatus.PASS, new OrderInvariants.PaymentConsistency().evaluate(rejected).status());
        var accepted = inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults());
        assertEquals(InvariantStatus.VIOLATION, new OrderInvariants.PaymentConsistency().evaluate(accepted).status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken", "null", "[]", "{}", "{\"state\":\"PAID\",\"state\":\"CREATED\"}"})
    void malformedResponsesCannotPass(String body) throws Exception {
        orderBody = body;
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults()));
    }

    @Test
    void missingWrongUnknownAndCoercedFieldsCannotPass() throws Exception {
        String valid = orderBody;
        for (String body : List.of(valid.replace("order-demo-001", "wrong-order"), valid.replace("PAID", "TYPO"),
                valid.replace("12.50", "\"12.50\""), valid.replace("12.50", "null"),
                valid.replace("\"currency\":\"GBP\",", ""), valid.replace("{", "{\"typo\":1,"))) {
            orderBody = body;
            assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults()));
        }
    }

    @Test
    void extremeExponentFromBoundedHttpResponseProducesBoundedViolationEvidence() throws Exception {
        orderBody = orderBody.replace("12.50", "1E+10000");
        var state = inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults());
        var result = new OrderInvariants.NoDoubleCapture().evaluate(state);
        assertEquals(InvariantStatus.VIOLATION, result.status());
        assertTrue(result.evidence().get("orderCapturedAmount").length() <= 128);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 500, 503, 307})
    void unexpectedHttpStatusOrUnvalidated404IsUnavailableAndRedirectsAreNotFollowed(int code) throws Exception {
        status = code;
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults()));
        assertEquals(2, requests.get());
    }

    @Test
    void bodyTimeoutAndResponseSizeLimitsPreventPass() throws Exception {
        hang = true;
        var options = new InspectionOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofSeconds(1), 10, 8192);
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), options));
        hang = false; gate.countDown();
        orderBody = "x".repeat(8193);
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults()));
    }

    @Test
    void connectionFailureIsUnavailable() throws Exception {
        disconnect = true;
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), InspectionOptions.defaults()));
    }

    @Test
    void entityLimitFailsClosedWithoutRequests() throws Exception {
        var options = new InspectionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2), 1, 8192);
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), options));
        assertEquals(0, requests.get());
    }

    @Test
    void overallDeadlinePreventsFurtherStateRequests() throws Exception {
        hang = true;
        var options = new InspectionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(100), 10, 8192);
        assertUnavailable(inspect(execution(OrderEventsExample.events(), false, false), options));
        assertEquals(1, requests.get());
    }

    @Test
    void linkedEntityLimitCannotProducePassFromPartialInspection() throws Exception {
        var options = new InspectionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2), 1, 8192);
        var state = inspect(execution(List.of(OrderEventsExample.events().getFirst()), false, false), options);
        assertUnavailable(state);
        assertEquals(1, requests.get());
    }

    @Test
    void malformedAcceptanceReceiptCannotConvertAbsenceIntoPass() throws Exception {
        absent = true;
        var state = inspect(execution(OrderEventsExample.events(), false, true), InspectionOptions.defaults());
        assertUnavailable(state);
    }

    @Test
    void maximumLengthBusinessId404RemainsLegitimateAbsence() throws Exception {
        absent = true;
        var source = OrderEventsExample.events().getFirst();
        var event = new Event(source.eventId(), source.type(), source.timestamp(), Map.of("orderId", "o".repeat(128)));
        var state = inspect(execution(List.of(event), true, false), InspectionOptions.defaults());
        assertEquals(Presence.ABSENT, state.orders().get("o".repeat(128)).presence());
    }

    @Test
    void businessIdCannotChangeOriginOrNavigateToAnotherPath() throws Exception {
        absent = true;
        var source = OrderEventsExample.events().getFirst();
        var event = new Event(source.eventId(), source.type(), source.timestamp(), Map.of("orderId", "../other?x=1"));
        inspect(execution(List.of(event), true, false), InspectionOptions.defaults());
        assertEquals("/orders/%2E%2E%2Fother%3Fx%3D1", lastPath);
    }

    @Test
    void interruptionIsPropagated() throws Exception {
        var execution = execution(OrderEventsExample.events(), false, false);
        Thread.currentThread().interrupt();
        try (var inspector = new OrderServiceInspector(origin(), InspectionOptions.defaults())) {
            assertThrows(InterruptedException.class, () -> inspector.inspect(execution));
        } finally { Thread.interrupted(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8080/", "http://example.com:8080/", "http://127.0.0.1:8080/events", "http://127.0.0.1/", "http://127.0.0.1:8080/?x=1"})
    void requiresExplicitLoopbackOrigin(String uri) {
        assertThrows(IllegalArgumentException.class, () -> new OrderServiceInspector(URI.create(uri), InspectionOptions.defaults()));
    }

    private URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }
    private OrderServiceState inspect(ExecutionReport execution, InspectionOptions options) throws Exception {
        try (var inspector = new OrderServiceInspector(origin(), options)) { return inspector.inspect(execution); }
    }
    private static void assertUnavailable(OrderServiceState state) {
        assertEquals(InvariantStatus.INCONCLUSIVE, new OrderInvariants.PaymentConsistency().evaluate(state).status());
        assertEquals(InvariantStatus.INCONCLUSIVE, new OrderInvariants.NoDoubleCapture().evaluate(state).status());
    }
    private static ExecutionReport execution(List<Event> events, boolean reject, boolean badReceipt) {
        var plan = new SequenceGenerator().generate(new Scenario("inspector", 1, events, new MutationConfig(false, 0, 0),
                List.of("orders.payment-consistent", "payments.no-double-capture")));
        var transport = new EventTransport() {
            public URI endpoint() { return URI.create("http://127.0.0.1:8080/events"); }
            public TransportResult send(Event event, Duration timeout) {
                return reject ? new TransportResult(DeliveryOutcome.HTTP_REJECTED, 404, "rejected", "HTTP 404")
                        : new TransportResult(DeliveryOutcome.SUCCESS, 200, badReceipt ? "{}" :
                        "{\"eventId\":\"" + event.eventId() + "\",\"duplicate\":false}", null);
            }
        };
        return new PlanExecutor().execute(plan, transport, ExecutionOptions.defaults());
    }
}

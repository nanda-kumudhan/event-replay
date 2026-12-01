package io.eventreplay.example.orders;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Deliberately incorrect, test-only HTTP implementation. Never packaged with the normal application. */
public final class FaultyOrderServiceFixture implements AutoCloseable {
    public enum Fault { DUPLICATE_CAPTURE, INCONSISTENT_STATES, UNAVAILABLE_STATE }
    private final HttpServer server;
    private final Fault fault;
    private final Set<UUID> accepted = new HashSet<>();
    private String orderId;
    private String paymentId;
    private String orderState;
    private String paymentState;
    private String currency;
    private BigDecimal authorised = BigDecimal.ZERO;
    private BigDecimal captured = BigDecimal.ZERO;

    public FaultyOrderServiceFixture(Fault fault) throws IOException {
        this.fault = fault;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/events", this::receive);
        server.createContext("/orders/", this::order);
        server.createContext("/payments/", this::payment);
        server.start();
    }
    public URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }

    private void receive(HttpExchange exchange) throws IOException {
        Event event = JsonSupport.newMapper().readValue(exchange.getRequestBody().readAllBytes(), Event.class);
        boolean duplicate = accepted.contains(event.eventId());
        if (duplicate) {
            // Explicitly faulty: a duplicate capture adds the full amount again.
            if (fault == Fault.DUPLICATE_CAPTURE && event.type().equals("payment.captured")) captured = captured.add(authorised);
        } else {
            switch (event.type()) {
                case "order.created" -> { orderId = (String) event.payload().get("orderId"); orderState = "CREATED"; }
                case "payment.authorised" -> {
                    if (orderId == null) { missing(exchange, "order", (String) event.payload().get("orderId")); return; }
                    paymentId = (String) event.payload().get("paymentId"); currency = (String) event.payload().get("currency");
                    authorised = new BigDecimal(event.payload().get("amount").toString());
                    orderState = "PAYMENT_AUTHORISED"; paymentState = "AUTHORISED";
                }
                case "payment.captured" -> {
                    if (orderId == null) { missing(exchange, "order", (String) event.payload().get("orderId")); return; }
                    if (paymentId == null) { missing(exchange, "payment", (String) event.payload().get("paymentId")); return; }
                    orderState = "PAID"; captured = authorised;
                    // Explicitly faulty: the order is paid but the linked payment stays authorised.
                    if (fault != Fault.INCONSISTENT_STATES) paymentState = "CAPTURED";
                }
                default -> { respond(exchange, 422, Map.of("code", "UNSUPPORTED_EVENT", "message", "test fixture unsupported type")); return; }
            }
            accepted.add(event.eventId());
        }
        respond(exchange, 200, Map.of("eventId", event.eventId(), "duplicate", duplicate));
    }

    private void order(HttpExchange exchange) throws IOException {
        if (fault == Fault.UNAVAILABLE_STATE) { respond(exchange, 503, Map.of("message", "deliberately unavailable test evidence")); return; }
        String id = exchange.getRequestURI().getPath().substring("/orders/".length());
        if (!id.equals(orderId)) { missing(exchange, "order", id); return; }
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", orderId); data.put("state", orderState); data.put("paymentId", paymentId);
        data.put("currency", currency); data.put("capturedAmount", captured);
        respond(exchange, 200, data);
    }

    private void payment(HttpExchange exchange) throws IOException {
        if (fault == Fault.UNAVAILABLE_STATE) { respond(exchange, 503, Map.of("message", "deliberately unavailable test evidence")); return; }
        String id = exchange.getRequestURI().getPath().substring("/payments/".length());
        if (!id.equals(paymentId)) { missing(exchange, "payment", id); return; }
        respond(exchange, 200, Map.of("paymentId", paymentId, "orderId", orderId, "state", paymentState, "currency", currency,
                "authorisedAmount", authorised, "capturedAmount", fault == Fault.INCONSISTENT_STATES ? BigDecimal.ZERO : captured));
    }

    private static void missing(HttpExchange exchange, String kind, String id) throws IOException {
        respond(exchange, 404, Map.of("code", "NOT_FOUND", "message", kind + " not found: " + id));
    }
    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JsonSupport.newMapper().writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }
    @Override public void close() { server.stop(0); }
}

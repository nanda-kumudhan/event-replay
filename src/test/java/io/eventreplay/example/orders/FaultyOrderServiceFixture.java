package io.eventreplay.example.orders;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Deliberately incorrect, test-only HTTP implementation. Never packaged with the normal application. */
public final class FaultyOrderServiceFixture implements AutoCloseable {
    public enum Fault { DUPLICATE_CAPTURE, INCONSISTENT_STATES, UNAVAILABLE_STATE }
    private final HttpServer server;
    private final Fault fault;
    private final Map<UUID, Event> accepted = new LinkedHashMap<>();
    private final Map<String, StoredOrder> orders = new LinkedHashMap<>();
    private final Map<String, StoredPayment> payments = new LinkedHashMap<>();

    private static class StoredOrder {
        final String id;
        String state = "CREATED";
        String paymentId;
        String currency;
        BigDecimal captured = BigDecimal.ZERO;
        StoredOrder(String id) { this.id = id; }
    }
    private static class StoredPayment {
        final String id, orderId, currency;
        final BigDecimal authorised;
        String state = "AUTHORISED";
        BigDecimal captured = BigDecimal.ZERO;
        StoredPayment(String id, String orderId, String currency, BigDecimal authorised) {
            this.id = id; this.orderId = orderId; this.currency = currency; this.authorised = authorised;
        }
    }

    public FaultyOrderServiceFixture(Fault fault) throws IOException {
        this.fault = fault;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/events", this::receive);
        server.createContext("/orders/", this::order);
        server.createContext("/payments/", this::payment);
        server.start();
    }
    public URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }
    public boolean isEmpty() { return orders.isEmpty() && payments.isEmpty() && accepted.isEmpty(); }

    private void receive(HttpExchange exchange) throws IOException {
        Event event = JsonSupport.newMapper().readValue(exchange.getRequestBody().readAllBytes(), Event.class);
        Event previous = accepted.get(event.eventId());
        if (previous != null && !previous.equals(event)) { conflict(exchange); return; }
        boolean duplicate = previous != null;
        String orderId = (String) event.payload().get("orderId");
        String paymentId = (String) event.payload().get("paymentId");
        StoredOrder order = orders.get(orderId);
        StoredPayment payment = payments.get(paymentId);
        if (duplicate) {
            // Explicitly faulty: a duplicate capture adds the full amount again to this payment and order.
            if (fault == Fault.DUPLICATE_CAPTURE && event.type().equals("payment.captured")) {
                payment.captured = payment.captured.add(payment.authorised);
                order.captured = order.captured.add(payment.authorised);
            }
        } else {
            switch (event.type()) {
                case "order.created" -> {
                    if (order != null) { conflict(exchange); return; }
                    orders.put(orderId, new StoredOrder(orderId));
                }
                case "payment.authorised" -> {
                    if (order == null) { missing(exchange, "order", orderId); return; }
                    if (!order.state.equals("CREATED") || payment != null) { conflict(exchange); return; }
                    payment = new StoredPayment(paymentId, orderId, (String) event.payload().get("currency"),
                            new BigDecimal(event.payload().get("amount").toString()));
                    payments.put(paymentId, payment);
                    order.paymentId = paymentId; order.currency = payment.currency; order.state = "PAYMENT_AUTHORISED";
                }
                case "payment.captured" -> {
                    if (order == null) { missing(exchange, "order", orderId); return; }
                    if (payment == null) { missing(exchange, "payment", paymentId); return; }
                    if (!order.state.equals("PAYMENT_AUTHORISED") || !payment.state.equals("AUTHORISED")
                            || !payment.orderId.equals(orderId) || !paymentId.equals(order.paymentId)
                            || payment.authorised.compareTo(new BigDecimal(event.payload().get("amount").toString())) != 0
                            || !payment.currency.equals(event.payload().get("currency"))) { conflict(exchange); return; }
                    order.state = "PAID"; order.captured = payment.authorised;
                    // Explicitly faulty: the order is paid but the linked payment stays authorised.
                    if (fault != Fault.INCONSISTENT_STATES) { payment.state = "CAPTURED"; payment.captured = payment.authorised; }
                }
                default -> { respond(exchange, 422, Map.of("code", "UNSUPPORTED_EVENT", "message", "test fixture unsupported type")); return; }
            }
            accepted.put(event.eventId(), event);
        }
        respond(exchange, 200, Map.of("eventId", event.eventId(), "duplicate", duplicate));
    }

    private void order(HttpExchange exchange) throws IOException {
        if (fault == Fault.UNAVAILABLE_STATE) { respond(exchange, 503, Map.of("message", "deliberately unavailable test evidence")); return; }
        String id = exchange.getRequestURI().getPath().substring("/orders/".length());
        StoredOrder order = orders.get(id);
        if (order == null) { missing(exchange, "order", id); return; }
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", order.id); data.put("state", order.state); data.put("paymentId", order.paymentId);
        data.put("currency", order.currency); data.put("capturedAmount", order.captured);
        respond(exchange, 200, data);
    }

    private void payment(HttpExchange exchange) throws IOException {
        if (fault == Fault.UNAVAILABLE_STATE) { respond(exchange, 503, Map.of("message", "deliberately unavailable test evidence")); return; }
        String id = exchange.getRequestURI().getPath().substring("/payments/".length());
        StoredPayment payment = payments.get(id);
        if (payment == null) { missing(exchange, "payment", id); return; }
        respond(exchange, 200, Map.of("paymentId", payment.id, "orderId", payment.orderId, "state", payment.state, "currency", payment.currency,
                "authorisedAmount", payment.authorised, "capturedAmount", payment.captured));
    }

    private static void conflict(HttpExchange exchange) throws IOException {
        respond(exchange, 409, Map.of("code", "CONFLICT", "message", "invalid transition or conflicting test event"));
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

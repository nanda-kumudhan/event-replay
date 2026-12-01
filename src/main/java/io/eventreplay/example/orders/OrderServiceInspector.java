package io.eventreplay.example.orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.execution.DeliveryOutcome;
import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.http.BoundedBodySubscriber;
import io.eventreplay.http.LocalHttpTarget;
import io.eventreplay.invariant.StateInspector;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static io.eventreplay.example.orders.OrderServiceState.*;

/** GET-only inspection of scenario entities and their observed links; no reset or mutation endpoint. */
public final class OrderServiceInspector implements StateInspector<OrderServiceState>, AutoCloseable {
    private final URI origin;
    private final InspectionOptions options;
    private final HttpClient client;
    private final ObjectMapper mapper = JsonSupport.newMapper();
    private record Target(boolean order, String id) { }

    public OrderServiceInspector(URI origin, InspectionOptions options) {
        this.origin = LocalHttpTarget.requireEndpoint(origin);
        if (!"/".equals(origin.getRawPath())) throw new IllegalArgumentException("inspection origin must end at / without a path");
        this.options = java.util.Objects.requireNonNull(options);
        client = HttpClient.newBuilder().connectTimeout(options.connectionTimeout()).version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null)).build();
    }

    @Override
    public OrderServiceState inspect(ExecutionReport execution) throws InterruptedException {
        long start = System.nanoTime();
        var orders = new LinkedHashMap<String, Observation<Order>>();
        var payments = new LinkedHashMap<String, Observation<Payment>>();
        var acceptedOrders = new LinkedHashSet<String>();
        var acceptedPayments = new LinkedHashSet<String>();
        var problems = new ArrayList<String>();
        var pending = new ArrayDeque<Target>();
        var discovered = new LinkedHashSet<Target>();
        for (var event : execution.plan().sourceEvents()) {
            for (String field : new String[] {"orderId", "paymentId"}) {
                Object value = event.payload().get(field);
                if (value instanceof String id && validId(id)) discovered.add(new Target(field.equals("orderId"), id));
                else if (value != null || field.equals("orderId")) problems.add("cannot identify payload." + field + " for " + event.eventId());
            }
        }
        for (var delivery : execution.deliveries()) {
            if (delivery.outcome() != DeliveryOutcome.SUCCESS) continue;
            var event = execution.plan().sourceEvents().get(delivery.delivery().sourceEventIndex());
            try {
                JsonNode receipt = mapper.readTree(delivery.responseBody());
                requireFields(receipt, Set.of("eventId", "duplicate"));
                if (delivery.httpStatus() != 200 || !text(receipt, "eventId", false).equals(event.eventId().toString())
                        || !receipt.get("duplicate").isBoolean()) throw new IllegalArgumentException("invalid receipt");
                if (event.payload().get("orderId") instanceof String id && validId(id)) acceptedOrders.add(id);
                if (event.payload().get("paymentId") instanceof String id && validId(id)) acceptedPayments.add(id);
            } catch (IOException | IllegalArgumentException exception) { problems.add("unusable acceptance receipt for " + event.eventId()); }
        }
        if (discovered.size() > options.maxEntities()) {
            problems.add("scenario entity scope exceeds maxEntities");
            return new OrderServiceState(orders, payments, acceptedOrders, acceptedPayments, problems);
        }
        pending.addAll(discovered);
        while (!pending.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Target target = pending.removeFirst();
            Observation<JsonNode> raw = retrieve(target, start);
            try {
                if (target.order()) {
                    Observation<Order> observation = raw.presence() == Presence.PRESENT ? Observation.present(order(raw.value(), target.id()))
                            : new Observation<>(raw.presence(), null, raw.detail());
                    orders.put(target.id(), observation);
                    if (observation.value() != null && observation.value().paymentId() != null) {
                        enqueue(new Target(false, observation.value().paymentId()), discovered, pending, problems);
                    }
                } else {
                    Observation<Payment> observation = raw.presence() == Presence.PRESENT ? Observation.present(payment(raw.value(), target.id()))
                            : new Observation<>(raw.presence(), null, raw.detail());
                    payments.put(target.id(), observation);
                    if (observation.value() != null) enqueue(new Target(true, observation.value().orderId()), discovered, pending, problems);
                }
            } catch (IllegalArgumentException exception) {
                if (target.order()) orders.put(target.id(), Observation.unavailable("malformed order response: " + exception.getMessage()));
                else payments.put(target.id(), Observation.unavailable("malformed payment response: " + exception.getMessage()));
            }
        }
        return new OrderServiceState(orders, payments, acceptedOrders, acceptedPayments, problems);
    }

    private void enqueue(Target target, Set<Target> discovered, ArrayDeque<Target> pending, ArrayList<String> problems) {
        if (discovered.contains(target)) return;
        if (discovered.size() >= options.maxEntities()) { problems.add("linked entity scope exceeds maxEntities"); return; }
        discovered.add(target);
        pending.addLast(target);
    }

    private Observation<JsonNode> retrieve(Target target, long start) throws InterruptedException {
        long attemptStart = System.nanoTime();
        long remaining = options.overallTimeout().toNanos() - (System.nanoTime() - start);
        if (remaining <= 0) return Observation.unavailable("overall inspection timeout");
        long budget = Math.min(remaining, options.requestTimeout().toNanos());
        String encoded = URLEncoder.encode(target.id(), StandardCharsets.UTF_8).replace("+", "%20").replace(".", "%2E");
        URI uri = origin.resolve((target.order() ? "orders/" : "payments/") + encoded);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(budget)).header("Accept", "application/json").GET().build();
        var subscriber = new AtomicReference<BoundedBodySubscriber>();
        var future = client.sendAsync(request, info -> {
            var body = new BoundedBodySubscriber(options.maxResponseBytes()); subscriber.set(body); return body;
        });
        try {
            long wait = budget - (System.nanoTime() - attemptStart);
            if (wait <= 0) throw new TimeoutException();
            var response = future.get(wait, TimeUnit.NANOSECONDS);
            if (response.statusCode() != 200 && response.statusCode() != 404) return Observation.unavailable("state HTTP " + response.statusCode());
            JsonNode json = mapper.readTree(response.body());
            if (response.statusCode() == 404) {
                requireFields(json, Set.of("code", "message"));
                String expected = (target.order() ? "order" : "payment") + " not found: " + target.id();
                if (!"NOT_FOUND".equals(text(json, "code", false)) || !json.get("message").isTextual()
                        || !expected.equals(json.get("message").textValue())) {
                    return Observation.unavailable("unrecognised state HTTP 404");
                }
                return Observation.absent();
            }
            return Observation.present(json);
        } catch (TimeoutException exception) {
            return Observation.unavailable("state request timed out");
        } catch (IOException | ExecutionException | IllegalArgumentException exception) {
            return Observation.unavailable("unusable state response: " + exception.getClass().getSimpleName());
        } finally {
            future.cancel(true);
            if (subscriber.get() != null) subscriber.get().cancel();
        }
    }

    private static Order order(JsonNode node, String id) {
        requireFields(node, Set.of("orderId", "state", "paymentId", "currency", "capturedAmount"));
        if (!id.equals(text(node, "orderId", false))) throw new IllegalArgumentException("orderId mismatch");
        return new Order(id, OrderStatus.valueOf(text(node, "state", false)), text(node, "paymentId", true),
                text(node, "currency", true), amount(node, "capturedAmount"));
    }

    private static Payment payment(JsonNode node, String id) {
        requireFields(node, Set.of("paymentId", "orderId", "state", "currency", "authorisedAmount", "capturedAmount"));
        if (!id.equals(text(node, "paymentId", false))) throw new IllegalArgumentException("paymentId mismatch");
        return new Payment(id, text(node, "orderId", false), PaymentStatus.valueOf(text(node, "state", false)),
                text(node, "currency", false), amount(node, "authorisedAmount"), amount(node, "capturedAmount"));
    }

    private static BigDecimal amount(JsonNode node, String field) {
        if (!node.get(field).isNumber()) throw new IllegalArgumentException(field + " must be a JSON number");
        return node.get(field).decimalValue();
    }

    private static String text(JsonNode node, String field, boolean nullable) {
        JsonNode value = node.get(field);
        if (nullable && value.isNull()) return null;
        if (!value.isTextual() || !validId(value.textValue())) throw new IllegalArgumentException(field + " must be a non-blank string of at most 128 characters");
        return value.textValue();
    }

    private static boolean validId(String id) { return !id.isBlank() && id.length() <= 128; }

    private static void requireFields(JsonNode node, Set<String> expected) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException("expected a JSON object");
        var actual = new LinkedHashSet<String>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected)) throw new IllegalArgumentException("expected fields " + expected.stream().sorted().toList());
    }

    @Override public void close() {
        client.shutdownNow();
        try { client.awaitTermination(Duration.ofSeconds(1)); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
    }
}

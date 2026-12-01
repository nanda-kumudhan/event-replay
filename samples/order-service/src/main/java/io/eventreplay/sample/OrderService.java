package io.eventreplay.sample;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static io.eventreplay.sample.BusinessException.Kind.CONFLICT;
import static io.eventreplay.sample.BusinessException.Kind.INVALID_EVENT;
import static io.eventreplay.sample.BusinessException.Kind.NOT_FOUND;
import static io.eventreplay.sample.BusinessException.Kind.UNSUPPORTED_EVENT;

/** All store operations share one lock so validation, state and deduplication are atomic. */
public final class OrderService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private final Map<String, Order> orders = new HashMap<>();
    private final Map<String, Payment> payments = new HashMap<>();
    private final Map<UUID, IncomingEvent> processed = new HashMap<>();

    public record Receipt(UUID eventId, boolean duplicate) { }

    public synchronized Receipt receive(IncomingEvent event) {
        if (event == null) {
            throw new BusinessException(INVALID_EVENT, "event is required");
        }
        IncomingEvent previous = processed.get(event.eventId());
        if (previous != null) {
            if (!previous.equals(event)) {
                throw new BusinessException(CONFLICT, "eventId was already used with different content");
            }
            return new Receipt(event.eventId(), true);
        }
        switch (event.type()) {
            case "order.created" -> create(event.payload());
            case "payment.authorised" -> authorise(event.payload());
            case "payment.captured" -> capture(event.payload());
            default -> throw new BusinessException(UNSUPPORTED_EVENT,
                    "supported event types: order.created, payment.authorised, payment.captured");
        }
        // Failed attempts are not recorded: they may be retried after their prerequisite arrives.
        processed.put(event.eventId(), event);
        return new Receipt(event.eventId(), false);
    }

    private void create(JsonNode payload) {
        String orderId = text(payload, "orderId");
        if (orders.containsKey(orderId)) {
            throw new BusinessException(CONFLICT, "order already exists: " + orderId);
        }
        orders.put(orderId, new Order(orderId, Order.State.CREATED, null, null, ZERO));
    }

    private void authorise(JsonNode payload) {
        String orderId = text(payload, "orderId");
        String paymentId = text(payload, "paymentId");
        BigDecimal amount = amount(payload);
        String currency = currency(payload);
        Order order = order(orderId);
        if (order.state() != Order.State.CREATED || payments.containsKey(paymentId)) {
            throw new BusinessException(CONFLICT, "authorisation requires a CREATED order and an unused paymentId");
        }
        Payment payment = new Payment(paymentId, orderId, Payment.State.AUTHORISED, currency, amount, ZERO);
        Order authorised = new Order(orderId, Order.State.PAYMENT_AUTHORISED, paymentId, currency, ZERO);
        payments.put(paymentId, payment);
        orders.put(orderId, authorised);
    }

    private void capture(JsonNode payload) {
        String orderId = text(payload, "orderId");
        String paymentId = text(payload, "paymentId");
        BigDecimal amount = amount(payload);
        String currency = currency(payload);
        Order order = order(orderId);
        Payment payment = payment(paymentId);
        if (!payment.orderId().equals(orderId) || !paymentId.equals(order.paymentId())) {
            throw new BusinessException(CONFLICT, "payment does not belong to this order");
        }
        if (payment.state() != Payment.State.AUTHORISED || order.state() != Order.State.PAYMENT_AUTHORISED) {
            throw new BusinessException(CONFLICT, "capture requires an AUTHORISED payment and a PAYMENT_AUTHORISED order");
        }
        if (!currency.equals(payment.currency()) || amount.compareTo(payment.authorisedAmount()) != 0) {
            throw new BusinessException(CONFLICT, "capture must match the full authorised amount and currency");
        }
        Payment captured = new Payment(paymentId, orderId, Payment.State.CAPTURED, currency,
                payment.authorisedAmount(), amount);
        Order paid = new Order(orderId, Order.State.PAID, paymentId, currency, amount);
        payments.put(paymentId, captured);
        orders.put(orderId, paid);
    }

    public synchronized Order order(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new BusinessException(NOT_FOUND, "order not found: " + orderId);
        }
        return order;
    }

    public synchronized Payment payment(String paymentId) {
        Payment payment = payments.get(paymentId);
        if (payment == null) {
            throw new BusinessException(NOT_FOUND, "payment not found: " + paymentId);
        }
        return payment;
    }

    /** Used by tests, never exposed over HTTP. A fresh process also starts empty. */
    public synchronized void reset() {
        orders.clear();
        payments.clear();
        processed.clear();
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank() || value.stringValue().length() > 128) {
            throw new BusinessException(INVALID_EVENT, "payload." + field + " must be a non-blank string (maximum 128 characters)");
        }
        return value.stringValue();
    }

    private static String currency(JsonNode payload) {
        String currency = text(payload, "currency");
        if (!currency.matches("[A-Z]{3}")) {
            throw new BusinessException(INVALID_EVENT, "payload.currency must contain three uppercase letters");
        }
        return currency;
    }

    private static BigDecimal amount(JsonNode payload) {
        JsonNode value = payload.get("amount");
        if (value == null || !value.isNumber()) {
            throw new BusinessException(INVALID_EVENT, "payload.amount must be a JSON number");
        }
        BigDecimal amount = value.decimalValue();
        if (amount.signum() <= 0 || amount.scale() > 2 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BusinessException(INVALID_EVENT,
                    "payload.amount must be positive, at most 9999999999999999.99, with at most two decimal places");
        }
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }
}

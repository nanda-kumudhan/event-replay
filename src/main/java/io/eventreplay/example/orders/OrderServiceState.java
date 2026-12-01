package io.eventreplay.example.orders;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable observations; unavailable evidence is different from a validated NOT_FOUND response. */
public record OrderServiceState(Map<String, Observation<Order>> orders, Map<String, Observation<Payment>> payments,
                                Set<String> acceptedOrders, Set<String> acceptedPayments, List<String> problems) {
    public OrderServiceState {
        orders = Collections.unmodifiableMap(new TreeMap<>(orders));
        payments = Collections.unmodifiableMap(new TreeMap<>(payments));
        acceptedOrders = Set.copyOf(acceptedOrders);
        acceptedPayments = Set.copyOf(acceptedPayments);
        problems = List.copyOf(problems);
    }

    public enum Presence { PRESENT, ABSENT, UNAVAILABLE }
    public enum OrderStatus { CREATED, PAYMENT_AUTHORISED, PAID }
    public enum PaymentStatus { AUTHORISED, CAPTURED }

    public record Order(String orderId, OrderStatus state, String paymentId, String currency, BigDecimal capturedAmount) {
        public Order { Objects.requireNonNull(orderId); Objects.requireNonNull(state); Objects.requireNonNull(capturedAmount); }
    }

    public record Payment(String paymentId, String orderId, PaymentStatus state, String currency,
                          BigDecimal authorisedAmount, BigDecimal capturedAmount) {
        public Payment {
            Objects.requireNonNull(paymentId); Objects.requireNonNull(orderId); Objects.requireNonNull(state);
            Objects.requireNonNull(currency); Objects.requireNonNull(authorisedAmount); Objects.requireNonNull(capturedAmount);
        }
    }

    public record Observation<T>(Presence presence, T value, String detail) {
        public Observation {
            Objects.requireNonNull(presence); Objects.requireNonNull(detail);
            if ((presence == Presence.PRESENT) != (value != null)) throw new IllegalArgumentException("only present observations contain a value");
        }
        public static <T> Observation<T> present(T value) { return new Observation<>(Presence.PRESENT, Objects.requireNonNull(value), "HTTP 200"); }
        public static <T> Observation<T> absent() { return new Observation<>(Presence.ABSENT, null, "validated HTTP 404 NOT_FOUND"); }
        public static <T> Observation<T> unavailable(String reason) { return new Observation<>(Presence.UNAVAILABLE, null, reason); }
    }
}

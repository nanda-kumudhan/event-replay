package io.eventreplay.example.orders;

import io.eventreplay.invariant.Invariant;
import io.eventreplay.invariant.InvariantRegistry;
import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.eventreplay.example.orders.OrderServiceState.*;

/** Rules for the fictional full-capture service, kept outside the generic invariant and execution packages. */
public final class OrderInvariants {
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private OrderInvariants() { }

    public static InvariantRegistry<OrderServiceState> registry() {
        return new InvariantRegistry<>(List.of(new PaymentConsistency(), new NoDoubleCapture()));
    }

    public static final class NoDoubleCapture implements Invariant<OrderServiceState> {
        public String id() { return "payments.no-double-capture"; }
        public String expectedBehaviour() { return "Final captured amounts are non-negative and do not exceed the associated positive authorisation."; }

        public InvariantResult evaluate(OrderServiceState state) {
            for (var entry : state.payments().entrySet()) {
                Payment payment = entry.getValue().value();
                if (payment == null) continue;
                var evidence = paymentEvidence(payment);
                if (!validMoney(payment.authorisedAmount()) || payment.authorisedAmount().signum() <= 0
                        || !validMoney(payment.capturedAmount())) {
                    return violation(this, "payments.invalid-amount.v1", "payment has an invalid monetary amount", evidence);
                }
                if (payment.capturedAmount().compareTo(payment.authorisedAmount()) > 0) {
                    return violation(this, "payments.captured-exceeds-authorised.v1", "captured payment exceeds its authorisation", evidence);
                }
            }
            for (var entry : state.orders().entrySet()) {
                Order order = entry.getValue().value();
                if (order == null) continue;
                var evidence = orderEvidence(order);
                if (!validMoney(order.capturedAmount())) return violation(this, "orders.invalid-captured-amount.v1", "order has an invalid captured amount", evidence);
                Payment payment = presentPayment(state, order.paymentId());
                if (payment != null && order.capturedAmount().compareTo(payment.authorisedAmount()) > 0) {
                    evidence.putAll(paymentEvidence(payment));
                    return violation(this, "orders.captured-exceeds-authorised.v1", "order captured amount exceeds its payment authorisation", evidence);
                }
            }
            for (var observation : state.orders().values()) {
                var order = observation.value();
                if (order != null && order.capturedAmount().signum() > 0 && presentPayment(state, order.paymentId()) == null) {
                    return inconclusive(this, "payment authorisation evidence is missing", orderEvidence(order));
                }
            }
            for (String id : state.acceptedPayments().stream().sorted().toList()) {
                if (presentPayment(state, id) == null) return inconclusive(this, "accepted payment cannot be inspected", Map.of("paymentId", id));
            }
            return finish(this, state);
        }
    }

    public static final class PaymentConsistency implements Invariant<OrderServiceState> {
        public String id() { return "orders.payment-consistent"; }
        public String expectedBehaviour() {
            return "Accepted entities exist; order/payment links, states, currency and exact full-capture amounts agree.";
        }

        public InvariantResult evaluate(OrderServiceState state) {
            for (String id : state.acceptedOrders().stream().sorted().toList()) {
                var order = state.orders().get(id);
                if (order != null && order.presence() == Presence.ABSENT) {
                    return violation(this, "orders.accepted-order-missing.v1", "accepted event's order is absent", Map.of("orderId", id, "observation", order.detail()));
                }
            }
            for (String id : state.acceptedPayments().stream().sorted().toList()) {
                var payment = state.payments().get(id);
                if (payment != null && payment.presence() == Presence.ABSENT) {
                    return violation(this, "payments.accepted-payment-missing.v1", "accepted event's payment is absent", Map.of("paymentId", id, "observation", payment.detail()));
                }
            }
            for (var entry : state.orders().entrySet()) {
                Order order = entry.getValue().value();
                if (order == null) continue;
                var evidence = orderEvidence(order);
                if (!validMoney(order.capturedAmount())) return violation(this, "orders.invalid-captured-amount.v1", "invalid order amount", evidence);
                if (order.state() == OrderStatus.CREATED) {
                    if (order.paymentId() != null || order.currency() != null || order.capturedAmount().signum() != 0) {
                        return violation(this, "orders.created-state-inconsistent.v1", "created order already contains payment effects", evidence);
                    }
                    continue;
                }
                if (order.paymentId() == null) return violation(this, "orders.payment-link-missing.v1", "payment state requires a payment link", evidence);
                var observation = state.payments().get(order.paymentId());
                if (observation == null || observation.presence() == Presence.UNAVAILABLE) continue;
                if (observation.presence() == Presence.ABSENT) return violation(this, "orders.linked-payment-missing.v1", "order's linked payment is absent", evidence);
                Payment payment = observation.value();
                evidence.putAll(paymentEvidence(payment));
                if (!order.orderId().equals(payment.orderId())) return violation(this, "orders.payment-link-mismatch.v1", "payment belongs to a different order", evidence);
                if (order.currency() == null || !order.currency().matches("[A-Z]{3}") || !order.currency().equals(payment.currency())) {
                    return violation(this, "orders.currency-mismatch.v1", "order and payment currencies do not agree", evidence);
                }
                if (order.state() == OrderStatus.PAYMENT_AUTHORISED) {
                    if (payment.state() != PaymentStatus.AUTHORISED || order.capturedAmount().signum() != 0 || payment.capturedAmount().signum() != 0) {
                        return violation(this, "orders.authorised-state-inconsistent.v1", "authorised order has inconsistent payment state or capture amounts", evidence);
                    }
                } else if (payment.state() != PaymentStatus.CAPTURED) {
                    return violation(this, "orders.paid-without-captured-payment.v1", "paid order lacks a captured payment", evidence);
                } else if (payment.authorisedAmount().signum() <= 0 || payment.capturedAmount().compareTo(payment.authorisedAmount()) != 0
                        || order.capturedAmount().compareTo(payment.capturedAmount()) != 0) {
                    return violation(this, "orders.capture-amount-mismatch.v1", "paid order and full payment amounts do not agree", evidence);
                }
            }
            for (var entry : state.payments().entrySet()) {
                Payment payment = entry.getValue().value();
                if (payment == null) continue;
                var evidence = paymentEvidence(payment);
                if (!validMoney(payment.authorisedAmount()) || payment.authorisedAmount().signum() <= 0 || !validMoney(payment.capturedAmount())) {
                    return violation(this, "payments.invalid-amount.v1", "payment contains invalid monetary values", evidence);
                }
                var observation = state.orders().get(payment.orderId());
                if (observation == null || observation.presence() == Presence.UNAVAILABLE) continue;
                if (observation.presence() == Presence.ABSENT || !payment.paymentId().equals(observation.value().paymentId())) {
                    return violation(this, "payments.order-link-mismatch.v1", "payment has no matching order link", evidence);
                }
            }
            return finish(this, state);
        }
    }

    private static InvariantResult finish(Invariant<OrderServiceState> check, OrderServiceState state) {
        if (!state.problems().isEmpty()) return inconclusive(check, "inspection scope or acceptance evidence is incomplete", Map.of("problem", state.problems().getFirst()));
        if (!state.orders().keySet().containsAll(state.acceptedOrders()) || !state.payments().keySet().containsAll(state.acceptedPayments())) {
            return inconclusive(check, "accepted entity observations are missing", Map.of());
        }
        for (var entry : state.orders().entrySet()) {
            if (entry.getValue().presence() == Presence.UNAVAILABLE) return inconclusive(check, "order evidence is unavailable", Map.of("orderId", entry.getKey(), "detail", entry.getValue().detail()));
            var order = entry.getValue().value();
            if (order != null && order.paymentId() != null && !state.payments().containsKey(order.paymentId())) {
                return inconclusive(check, "linked payment observation is missing", orderEvidence(order));
            }
        }
        for (var entry : state.payments().entrySet()) {
            if (entry.getValue().presence() == Presence.UNAVAILABLE) return inconclusive(check, "payment evidence is unavailable", Map.of("paymentId", entry.getKey(), "detail", entry.getValue().detail()));
            var payment = entry.getValue().value();
            if (payment != null && !state.orders().containsKey(payment.orderId())) return inconclusive(check, "linked order observation is missing", paymentEvidence(payment));
        }
        if (state.orders().isEmpty() && state.payments().isEmpty()) return inconclusive(check, "no business entities could be scoped", Map.of());
        var evidence = new LinkedHashMap<String, String>();
        state.orders().forEach((id, observation) -> {
            evidence.put("orders." + id + ".presence", observation.presence().name());
            if (observation.value() != null) orderEvidence(observation.value()).forEach((key, value) -> evidence.put("orders." + id + "." + key, value));
        });
        state.payments().forEach((id, observation) -> {
            evidence.put("payments." + id + ".presence", observation.presence().name());
            if (observation.value() != null) paymentEvidence(observation.value()).forEach((key, value) -> evidence.put("payments." + id + "." + key, value));
        });
        return new InvariantResult(check.id(), InvariantStatus.PASS, "inspected final state satisfies this rule; validated absences are permitted",
                check.expectedBehaviour(), evidence, null);
    }

    private static Payment presentPayment(OrderServiceState state, String id) {
        if (id == null) return null;
        var observation = state.payments().get(id);
        return observation == null ? null : observation.value();
    }

    private static boolean validMoney(BigDecimal value) {
        return value.signum() >= 0 && value.compareTo(MAX_AMOUNT) <= 0 && value.stripTrailingZeros().scale() <= 2;
    }

    private static String decimalEvidence(BigDecimal value) {
        // A short JSON number such as 1E+1000000000 must not allocate a billion-character report.
        return Math.abs((long) value.scale()) <= 18 && value.precision() <= 38 ? value.toPlainString() : value.toString();
    }

    private static LinkedHashMap<String, String> orderEvidence(Order order) {
        var data = new LinkedHashMap<String, String>();
        data.put("orderId", order.orderId()); data.put("orderState", order.state().name());
        data.put("orderPaymentId", String.valueOf(order.paymentId())); data.put("orderCurrency", String.valueOf(order.currency()));
        data.put("orderCapturedAmount", decimalEvidence(order.capturedAmount()));
        return data;
    }

    private static LinkedHashMap<String, String> paymentEvidence(Payment payment) {
        var data = new LinkedHashMap<String, String>();
        data.put("paymentId", payment.paymentId()); data.put("paymentOrderId", payment.orderId()); data.put("paymentState", payment.state().name());
        data.put("paymentCurrency", payment.currency()); data.put("authorisedAmount", decimalEvidence(payment.authorisedAmount()));
        data.put("paymentCapturedAmount", decimalEvidence(payment.capturedAmount()));
        return data;
    }

    private static InvariantResult violation(Invariant<?> check, String classification, String explanation, Map<String, String> evidence) {
        return new InvariantResult(check.id(), InvariantStatus.VIOLATION, explanation, check.expectedBehaviour(), evidence, classification);
    }
    private static InvariantResult inconclusive(Invariant<?> check, String explanation, Map<String, String> evidence) {
        return new InvariantResult(check.id(), InvariantStatus.INCONCLUSIVE, explanation, check.expectedBehaviour(), evidence, "inspection.evidence-unavailable");
    }
}

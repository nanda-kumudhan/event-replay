package io.eventreplay.example.orders;

import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.eventreplay.example.orders.OrderServiceState.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderInvariantsTest {
    private static final OrderInvariants.PaymentConsistency CONSISTENCY = new OrderInvariants.PaymentConsistency();
    private static final OrderInvariants.NoDoubleCapture CAPTURE = new OrderInvariants.NoDoubleCapture();

    @Test
    void completeValidCapturePassesBothChecksWithNumericScaleIndependentEquality() {
        var state = paid("12.50", "12.5", "12.500");
        assertEquals(InvariantStatus.PASS, CONSISTENCY.evaluate(state).status());
        assertEquals(InvariantStatus.PASS, CAPTURE.evaluate(state).status());
    }

    @Test
    void explicitlyFaultyDuplicateCaptureIsConfirmedWithStableRuleAndExactEvidence() {
        var result = CAPTURE.evaluate(paid("12.50", "25.00", "25.00"));
        assertEquals(InvariantStatus.VIOLATION, result.status());
        assertEquals("payments.captured-exceeds-authorised.v1", result.failureClassification());
        assertEquals("25.00", result.evidence().get("paymentCapturedAmount"));
        assertEquals(result.failureClassification(), CAPTURE.evaluate(paid("0.10", "0.20", "0.20")).failureClassification());
        assertEquals(InvariantStatus.VIOLATION, CONSISTENCY.evaluate(paid("12.50", "25.00", "25.00")).status());
    }

    @Test
    void onePennyDifferenceAtLargeValuesCannotBeLostToFloatingPoint() {
        var result = CAPTURE.evaluate(paid("9007199254740993.00", "9007199254740993.01", "9007199254740993.01"));
        assertEquals("payments.captured-exceeds-authorised.v1", result.failureClassification());
        assertEquals(InvariantStatus.PASS, CAPTURE.evaluate(paid("0.30", "0.30", "0.30")).status());
    }

    @Test
    void extremeDecimalExponentCannotExpandIntoUnboundedEvidence() {
        var result = CAPTURE.evaluate(paid("12.50", "1E+10000", "0"));
        assertEquals(InvariantStatus.VIOLATION, result.status());
        assertTrue(result.evidence().get("paymentCapturedAmount").length() <= 128);
        assertEquals(new BigDecimal("1E+10000"), new BigDecimal(result.evidence().get("paymentCapturedAmount")));
        result = CAPTURE.evaluate(paid("12.50", "100E+2147483647", "0"));
        assertEquals(InvariantStatus.VIOLATION, result.status());
        assertTrue(result.evidence().get("paymentCapturedAmount").length() <= 128);
    }

    @Test
    void inconsistentPaidOrderAndAuthorisedPaymentIsDetected() {
        var state = state(new Order("o", OrderStatus.PAID, "p", "GBP", amount("12.50")),
                new Payment("p", "o", PaymentStatus.AUTHORISED, "GBP", amount("12.50"), BigDecimal.ZERO));
        assertEquals("orders.paid-without-captured-payment.v1", CONSISTENCY.evaluate(state).failureClassification());
    }

    @Test
    void currencyMismatchAndCrossLinkedEntitiesAreViolations() {
        var order = new Order("o", OrderStatus.PAID, "p", "USD", amount("12.50"));
        var payment = new Payment("p", "o", PaymentStatus.CAPTURED, "GBP", amount("12.50"), amount("12.50"));
        assertEquals("orders.currency-mismatch.v1", CONSISTENCY.evaluate(state(order, payment)).failureClassification());
        payment = new Payment("p", "another-order", PaymentStatus.CAPTURED, "USD", amount("12.50"), amount("12.50"));
        assertEquals("orders.payment-link-mismatch.v1", CONSISTENCY.evaluate(state(order, payment)).failureClassification());
    }

    @Test
    void orderOnlyExtraCaptureIsDetectedEvenWhenPaymentAmountIsCorrect() {
        assertEquals("orders.captured-exceeds-authorised.v1", CAPTURE.evaluate(paid("12.50", "12.50", "25.00")).failureClassification());
    }

    @Test
    void paidOrderRequiresFullAmountAndCapturedPaymentEvidence() {
        assertEquals("orders.capture-amount-mismatch.v1", CONSISTENCY.evaluate(paid("12.50", "10.00", "10.00")).failureClassification());
        var order = new Order("o", OrderStatus.PAID, "p", "GBP", amount("12.50"));
        var missing = new OrderServiceState(Map.of("o", Observation.present(order)), Map.of("p", Observation.absent()), Set.of(), Set.of(), List.of());
        assertEquals("orders.linked-payment-missing.v1", CONSISTENCY.evaluate(missing).failureClassification());
        assertEquals(InvariantStatus.INCONCLUSIVE, CAPTURE.evaluate(missing).status());
    }

    @Test
    void correctlyRejectedEventsMayLeaveLegitimatelyAbsentEntities() {
        var absent = new OrderServiceState(Map.of("o", Observation.absent()), Map.of("p", Observation.absent()), Set.of(), Set.of(), List.of());
        assertEquals(InvariantStatus.PASS, CONSISTENCY.evaluate(absent).status());
        assertEquals(InvariantStatus.PASS, CAPTURE.evaluate(absent).status());
        var created = new OrderServiceState(Map.of("o", Observation.present(new Order("o", OrderStatus.CREATED, null, null, BigDecimal.ZERO))),
                Map.of("p", Observation.absent()), Set.of("o"), Set.of(), List.of());
        assertEquals(InvariantStatus.PASS, CONSISTENCY.evaluate(created).status());
    }

    @Test
    void missingAcceptedEntitiesAreNotAFalsePass() {
        var absent = new OrderServiceState(Map.of("o", Observation.absent()), Map.of("p", Observation.absent()), Set.of("o"), Set.of("p"), List.of());
        assertEquals("orders.accepted-order-missing.v1", CONSISTENCY.evaluate(absent).failureClassification());
        assertEquals(InvariantStatus.INCONCLUSIVE, CAPTURE.evaluate(absent).status());
    }

    @Test
    void unavailableEvidenceAndIncompleteScopeNeverPass() {
        List<OrderServiceState> states = List.of(
                new OrderServiceState(Map.of("o", Observation.unavailable("timeout")), Map.of(), Set.of(), Set.of(), List.of()),
                new OrderServiceState(Map.of(), Map.of(), Set.of(), Set.of(), List.of()),
                new OrderServiceState(Map.of("o", Observation.absent()), Map.of(), Set.of(), Set.of(), List.of("scope missing")),
                new OrderServiceState(Map.of("o", Observation.present(new Order("o", OrderStatus.CREATED, null, null, BigDecimal.ZERO))),
                        Map.of(), Set.of("unknown-order"), Set.of(), List.of()),
                new OrderServiceState(Map.of("o", Observation.present(new Order("o", OrderStatus.PAID, "p", "GBP", amount("12.50")))),
                        Map.of(), Set.of(), Set.of(), List.of()));
        for (var state : states) {
            assertEquals(InvariantStatus.INCONCLUSIVE, CONSISTENCY.evaluate(state).status());
            assertEquals(InvariantStatus.INCONCLUSIVE, CAPTURE.evaluate(state).status());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "0.001", "10000000000000000.00"})
    void invalidMonetaryValuesAreBusinessViolations(String captured) {
        assertEquals(InvariantStatus.VIOLATION, CAPTURE.evaluate(paid("12.50", captured, captured)).status());
    }

    @Test
    void authorisedAndCreatedStatesMustNotContainCaptureEffects() {
        var order = new Order("o", OrderStatus.PAYMENT_AUTHORISED, "p", "GBP", BigDecimal.ZERO);
        var payment = new Payment("p", "o", PaymentStatus.AUTHORISED, "GBP", amount("12.50"), amount("1.00"));
        assertEquals("orders.authorised-state-inconsistent.v1", CONSISTENCY.evaluate(state(order, payment)).failureClassification());
        order = new Order("o", OrderStatus.CREATED, null, null, amount("1.00"));
        assertEquals("orders.created-state-inconsistent.v1", CONSISTENCY.evaluate(state(order, payment)).failureClassification());
    }

    @Test
    void observationContainersAndResultsAreImmutable() {
        var orders = new LinkedHashMap<String, Observation<Order>>();
        orders.put("o", Observation.absent());
        var problems = new ArrayList<String>();
        var state = new OrderServiceState(orders, Map.of(), Set.of(), Set.of(), problems);
        orders.clear(); problems.add("changed");
        assertEquals(1, state.orders().size());
        assertTrue(state.problems().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> state.orders().clear());
        assertThrows(UnsupportedOperationException.class, () -> CAPTURE.evaluate(paid("12.50", "25", "25")).evidence().clear());
    }

    private static OrderServiceState paid(String authorised, String paymentCaptured, String orderCaptured) {
        return state(new Order("o", OrderStatus.PAID, "p", "GBP", amount(orderCaptured)),
                new Payment("p", "o", PaymentStatus.CAPTURED, "GBP", amount(authorised), amount(paymentCaptured)));
    }
    private static OrderServiceState state(Order order, Payment payment) {
        return new OrderServiceState(Map.of(order.orderId(), Observation.present(order)), Map.of(payment.paymentId(), Observation.present(payment)), Set.of(), Set.of(), List.of());
    }
    private static BigDecimal amount(String value) { return new BigDecimal(value); }
}

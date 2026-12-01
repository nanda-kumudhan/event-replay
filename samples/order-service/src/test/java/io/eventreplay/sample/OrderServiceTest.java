package io.eventreplay.sample;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static io.eventreplay.sample.BusinessException.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OrderServiceTest extends PostgresTestSupport {
    private static final JsonMapper JSON;
    static {
        var builder = JsonMapper.builder();
        new JsonConfiguration().strictJson().customize(builder);
        JSON = builder.build();
    }
    @Autowired OrderService service;

    @Test
    void createsAuthorisesAndCapturesAnOrder() {
        service.receive(created());
        assertEquals(Order.State.CREATED, service.order("order-1").state());
        service.receive(authorised("12.50"));
        assertEquals(Order.State.PAYMENT_AUTHORISED, service.order("order-1").state());
        assertEquals(Payment.State.AUTHORISED, service.payment("payment-1").state());
        assertEquals(new BigDecimal("0.00"), service.payment("payment-1").capturedAmount());
        service.receive(captured(3, "12.50"));
        assertEquals(Order.State.PAID, service.order("order-1").state());
        assertEquals(Payment.State.CAPTURED, service.payment("payment-1").state());
        assertEquals(new BigDecimal("12.50"), service.order("order-1").capturedAmount());
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void duplicateDeliveryIsANoOpEvenAfterLaterTransitions() {
        var create = created();
        var auth = authorised("12.50");
        var capture = captured(3, "12.50");
        assertFalse(service.receive(create).duplicate());
        assertFalse(service.receive(auth).duplicate());
        assertFalse(service.receive(capture).duplicate());
        var paid = service.order("order-1");
        for (var event : List.of(create, auth, capture)) {
            assertTrue(service.receive(event).duplicate());
        }
        assertEquals(paid, service.order("order-1"));
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void rejectsASecondCaptureWithANewEventId() {
        ready("12.50");
        service.receive(captured(3, "12.50"));
        expect(CONFLICT, () -> service.receive(captured(4, "12.50")));
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void rejectsReusedEventIdsWithChangedPayloadTypeOrTimestamp() {
        service.receive(created());
        expect(CONFLICT, () -> service.receive(event(1, "order.created", "{\"orderId\":\"other\"}")));
        expect(CONFLICT, () -> service.receive(event(1, "payment.captured", "{\"orderId\":\"order-1\"}")));
        var old = created();
        expect(CONFLICT, () -> service.receive(new IncomingEvent(old.eventId(), old.type(),
                old.timestamp().plusSeconds(1), old.payload())));
        expect(NOT_FOUND, () -> service.order("other"));
    }

    @Test
    void rejectsMissingEntitiesAndAllowsFailedEventsToBeRetried() {
        expect(NOT_FOUND, () -> service.receive(authorised("12.50")));
        expect(NOT_FOUND, () -> service.receive(captured(3, "12.50")));
        service.receive(created());
        expect(NOT_FOUND, () -> service.payment("payment-1"));
        expect(NOT_FOUND, () -> service.receive(captured(3, "12.50")));
        service.receive(authorised("12.50"));
        service.receive(captured(3, "12.50"));
        assertEquals(Order.State.PAID, service.order("order-1").state());
    }

    @Test
    void rejectsRepeatedBusinessCreationAndAuthorisationUnderNewIds() {
        ready("12.50");
        expect(CONFLICT, () -> service.receive(event(4, "order.created", "{\"orderId\":\"order-1\"}")));
        expect(CONFLICT, () -> service.receive(event(5, "payment.authorised", authorised("12.50").payload())));
        service.receive(event(6, "order.created", "{\"orderId\":\"other\"}"));
        expect(CONFLICT, () -> service.receive(event(7, "payment.authorised",
                "{\"orderId\":\"other\",\"paymentId\":\"payment-1\",\"amount\":12.50,\"currency\":\"GBP\"}")));
        assertEquals(Order.State.CREATED, service.order("other").state());
    }

    @ParameterizedTest
    @ValueSource(strings = {"12.49", "12.51"})
    void captureMustMatchTheFullAuthorisedAmount(String amount) {
        ready("12.50");
        expect(CONFLICT, () -> service.receive(captured(3, amount)));
        assertEquals(new BigDecimal("0.00"), service.payment("payment-1").capturedAmount());
        service.receive(captured(3, "12.50"));
    }

    @Test
    void rejectsWrongCurrencyAndCrossOrderCaptureWithoutChangingState() {
        ready("12.50");
        service.receive(event(4, "order.created", "{\"orderId\":\"other\"}"));
        expect(CONFLICT, () -> service.receive(event(5, "payment.captured",
                "{\"orderId\":\"other\",\"paymentId\":\"payment-1\",\"amount\":12.50,\"currency\":\"GBP\"}")));
        expect(CONFLICT, () -> service.receive(event(6, "payment.captured",
                "{\"orderId\":\"order-1\",\"paymentId\":\"payment-1\",\"amount\":12.50,\"currency\":\"USD\"}")));
        assertEquals(Payment.State.AUTHORISED, service.payment("payment-1").state());
        assertEquals(Order.State.CREATED, service.order("other").state());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "12.500", "10000000000000000", "\"12.50\"", "null", "true"})
    void rejectsInvalidMonetaryAmountsWithoutCreatingPayments(String amount) {
        service.receive(created());
        expect(INVALID_EVENT, () -> service.receive(authorised(amount)));
        expect(NOT_FOUND, () -> service.payment("payment-1"));
        assertEquals(Order.State.CREATED, service.order("order-1").state());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.10", "0.30", "9007199254740993.01", "9999999999999999.99"})
    void preservesExactMoneyWithoutBinaryFloatingPoint(String amount) {
        ready(amount);
        service.receive(captured(3, amount));
        assertEquals(new BigDecimal(amount), service.payment("payment-1").authorisedAmount());
        assertEquals(new BigDecimal(amount), service.payment("payment-1").capturedAmount());
    }

    @Test
    void validatesPayloadFieldsAndUnsupportedEventTypes() {
        expect(INVALID_EVENT, () -> service.receive(event(1, "order.created", "{}")));
        expect(INVALID_EVENT, () -> service.receive(event(1, "order.created", "{\"orderId\": 1}")));
        service.receive(created());
        expect(INVALID_EVENT, () -> service.receive(event(2, "payment.authorised",
                "{\"orderId\":\"order-1\",\"paymentId\":\"payment-1\",\"amount\":1,\"currency\":\"gbp\"}")));
        expect(UNSUPPORTED_EVENT, () -> service.receive(event(3, "unrecognised", "{}")));
    }

    @Test
    void eventSnapshotCannotBeChangedThroughInputOrAccessors() {
        ObjectNode payload = (ObjectNode) JSON.readTree("{\"orderId\":\"order-1\"}");
        var event = event(1, "order.created", payload);
        service.receive(event);
        payload.put("orderId", "other");
        ((ObjectNode) event.payload()).put("orderId", "also-other");
        assertTrue(service.receive(created()).duplicate());
        assertEquals("order-1", service.order("order-1").orderId());
    }

    @Test
    void concurrentDuplicatesCaptureOnlyOnce() throws Exception {
        ready("12.50");
        var capture = captured(3, "12.50");
        try (var executor = Executors.newFixedThreadPool(4)) {
            Callable<OrderService.Receipt> action = () -> service.receive(capture);
            var receipts = executor.invokeAll(java.util.Collections.nCopies(16, action));
            int applied = 0;
            for (var receipt : receipts) {
                if (!receipt.get().duplicate()) applied++;
            }
            assertEquals(1, applied);
        }
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void isolatedTestCleanupClearsEntitiesAndTheDeduplicationLedger() {
        ready("12.50");
        clearTestDatabase();
        expect(NOT_FOUND, () -> service.order("order-1"));
        expect(NOT_FOUND, () -> service.payment("payment-1"));
        assertFalse(service.receive(created()).duplicate());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM payments", Integer.class));
    }

    private void ready(String amount) {
        service.receive(created());
        service.receive(authorised(amount));
    }

    static IncomingEvent created() {
        return event(1, "order.created", "{\"orderId\":\"order-1\"}");
    }

    static IncomingEvent authorised(String amount) {
        return event(2, "payment.authorised", paymentPayload(amount));
    }

    static IncomingEvent captured(int id, String amount) {
        return event(id, "payment.captured", paymentPayload(amount));
    }

    private static String paymentPayload(String amount) {
        return "{\"orderId\":\"order-1\",\"paymentId\":\"payment-1\",\"amount\":" + amount + ",\"currency\":\"GBP\"}";
    }

    static IncomingEvent event(int id, String type, String payload) {
        return event(id, type, JSON.readTree(payload));
    }

    static IncomingEvent event(int id, String type, JsonNode payload) {
        return new IncomingEvent(new UUID(0, id), type, Instant.parse("2026-01-01T12:00:00Z"), payload);
    }

    private static void expect(BusinessException.Kind kind, Runnable action) {
        assertEquals(kind, assertThrows(BusinessException.class, action::run).kind());
    }
}

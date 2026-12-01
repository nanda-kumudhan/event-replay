package io.eventreplay.sample;

import io.eventreplay.sample.persistence.OrderRepository;
import io.eventreplay.sample.persistence.PaymentRepository;
import io.eventreplay.sample.persistence.ProcessedEventRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static io.eventreplay.sample.OrderServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PersistenceTransactionTest extends PostgresTestSupport {
    @Autowired OrderService service;
    @Autowired OrderRepository orders;
    @Autowired PaymentRepository payments;
    @Autowired ProcessedEventRepository processed;
    @Autowired EntityManager entityManager;
    @Autowired JsonMapper mapper;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void acceptedEventsAreReloadedByANewServiceInstanceWithoutLosingNanosecondsOrNestedData() {
        var original = event(1, "order.created", """
                {"orderId":"order-1","nested":{"items":[null,true,1,12.50],"meta":{"label":"fictional"}}}
                """);
        original = new IncomingEvent(original.eventId(), original.type(),
                Instant.parse("2026-01-01T12:00:00.123456789Z"), original.payload());
        service.receive(original);
        OrderService anotherInstance = new OrderService(orders, payments, processed, entityManager, mapper);
        var transaction = new TransactionTemplate(transactionManager);
        var retry = original;
        assertTrue(transaction.execute(status -> anotherInstance.receive(retry)).duplicate());
        var conflicting = new IncomingEvent(original.eventId(), original.type(),
                original.timestamp().plusNanos(1), original.payload());
        assertThrows(BusinessException.class, () -> service.receive(conflicting));
        assertEquals(1, count("processed_events"));
        assertEquals(original.timestamp().toString(), jdbc.queryForObject(
                "SELECT event_timestamp FROM processed_events", String.class));
    }

    @Test
    void databaseLockProtectsConcurrentDuplicatesAcrossServiceInstances() throws Exception {
        ready();
        var capture = captured(3, "12.50");
        var other = new OrderService(orders, payments, processed, entityManager, mapper);
        var transaction = new TransactionTemplate(transactionManager);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return service.receive(capture); });
            var second = executor.submit(() -> {
                start.await();
                return transaction.execute(status -> other.receive(capture));
            });
            start.countDown();
            assertNotEquals(first.get().duplicate(), second.get().duplicate());
        }
        assertEquals(3, count("processed_events"));
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void simultaneousConflictingIdentitiesCannotOverwriteTheWinner() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Object> first = () -> attemptAfter(start, event(1, "order.created", "{\"orderId\":\"first\"}"));
            Callable<Object> second = () -> attemptAfter(start, event(1, "order.created", "{\"orderId\":\"second\"}"));
            var a = executor.submit(first);
            var b = executor.submit(second);
            start.countDown();
            var results = List.of(a.get(), b.get());
            assertEquals(1, results.stream().filter(OrderService.Receipt.class::isInstance).count());
            assertEquals(1, results.stream().filter(BusinessException.Kind.CONFLICT::equals).count());
        }
        assertEquals(1, count("orders"));
        assertEquals(1, count("processed_events"));
        String winner = jdbc.queryForObject("SELECT order_id FROM orders", String.class);
        assertEquals(winner, mapper.readTree(jdbc.queryForObject("SELECT payload FROM processed_events", String.class))
                .get("orderId").stringValue());
    }

    @Test
    void distinctCaptureIdsCannotProduceMoreThanOneCapture() throws Exception {
        ready();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> attemptAfter(start, captured(3, "12.50")));
            var b = executor.submit(() -> attemptAfter(start, captured(4, "12.50")));
            start.countDown();
            var results = List.of(a.get(), b.get());
            assertEquals(1, results.stream().filter(OrderService.Receipt.class::isInstance).count());
            assertEquals(1, results.stream().filter(BusinessException.Kind.CONFLICT::equals).count());
        }
        assertEquals(3, count("processed_events"));
        assertEquals(new BigDecimal("12.50"), service.payment("payment-1").capturedAmount());
    }

    @Test
    void invalidEventsLeaveNeitherBusinessRowsNorLedgerEntries() {
        assertThrows(BusinessException.class, () -> service.receive(authorised("12.50")));
        assertThrows(BusinessException.class, () -> service.receive(event(7, "unsupported", "{}")));
        assertEquals(0, count("orders"));
        assertEquals(0, count("payments"));
        assertEquals(0, count("processed_events"));
        ready();
        assertThrows(BusinessException.class, () -> service.receive(captured(3, "12.49")));
        assertEquals(Order.State.PAYMENT_AUTHORISED, service.order("order-1").state());
        assertEquals(Payment.State.AUTHORISED, service.payment("payment-1").state());
        assertEquals(new BigDecimal("0.00"), service.payment("payment-1").capturedAmount());
        assertEquals(2, count("processed_events"));
    }

    @Test
    void aCommitTimeFailureRollsBackOrderPaymentAndLedgerTogether() {
        ready();
        var capture = captured(3, "12.50");
        // Explicit test-only database fault. The normal migration and application contain no faulty fixture.
        jdbc.execute("""
                CREATE FUNCTION er004_test_commit_failure() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.event_id = '%s'::uuid THEN
                    IF NOT EXISTS (SELECT 1 FROM orders WHERE order_id = 'order-1' AND state = 'PAID')
                       OR NOT EXISTS (SELECT 1 FROM payments WHERE payment_id = 'payment-1'
                                      AND state = 'CAPTURED' AND captured_amount = 12.50) THEN
                      RAISE EXCEPTION 'test setup did not reach all capture writes';
                    END IF;
                    RAISE EXCEPTION USING ERRCODE = '23514',
                        MESSAGE = 'test-only forced failure after all capture writes';
                  END IF;
                  RETURN NEW;
                END $$
                """.formatted(capture.eventId()));
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER er004_test_commit_failure
                AFTER INSERT ON processed_events DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION er004_test_commit_failure()
                """);
        try {
            var failure = assertThrows(DataIntegrityViolationException.class, () -> service.receive(capture));
            assertTrue(failure.getMostSpecificCause().getMessage().contains("forced failure after all capture writes"));
            assertEquals(Order.State.PAYMENT_AUTHORISED, service.order("order-1").state());
            assertEquals(Payment.State.AUTHORISED, service.payment("payment-1").state());
            assertEquals(new BigDecimal("0.00"), service.payment("payment-1").capturedAmount());
            assertEquals(2, count("processed_events"));
        } finally {
            jdbc.execute("DROP TRIGGER er004_test_commit_failure ON processed_events");
            jdbc.execute("DROP FUNCTION er004_test_commit_failure()");
        }
        assertFalse(service.receive(capture).duplicate());
        assertEquals(Order.State.PAID, service.order("order-1").state());
        assertEquals(3, count("processed_events"));
    }

    @Test
    void primaryAndForeignKeysAndNumericChecksRejectInvalidDatabaseWrites() {
        service.receive(created());
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO orders VALUES ('order-1', 'CREATED', NULL, NULL, 0)"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO payments VALUES ('bad', 'missing', 'AUTHORISED', 'GBP', 1, 0)"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO payments VALUES ('bad', 'order-1', 'AUTHORISED', 'GBP', -1, 0)"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO processed_events SELECT * FROM processed_events"));
        assertEquals(1, count("orders"));
        assertEquals(0, count("payments"));
        assertEquals(1, count("processed_events"));
    }

    private Object attemptAfter(CountDownLatch start, IncomingEvent event) throws InterruptedException {
        start.await();
        try {
            return service.receive(event);
        } catch (BusinessException failure) {
            return failure.kind();
        }
    }

    private void ready() {
        service.receive(created());
        service.receive(authorised("12.50"));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}

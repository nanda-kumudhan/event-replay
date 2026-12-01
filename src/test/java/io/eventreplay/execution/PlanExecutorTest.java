package io.eventreplay.execution;

import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.generation.DeliveryOccurrence;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.scenario.MutationConfig;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlanExecutorTest {
    private final FakeTiming clock = new FakeTiming();
    private final FakeTransport transport = new FakeTransport();
    private static final TransportResult OK = new TransportResult(DeliveryOutcome.SUCCESS, 200, "ok", null);

    @Test
    void consumesSavedOccurrenceOrderAndPreservesDuplicatesWithoutRegenerating() throws Exception {
        var source = events(2);
        var plan = new ExecutionPlan("saved", 42, "another-generator-version", new MutationConfig(true, 1, 20),
                source, List.of(new DeliveryOccurrence(0, 1, 0, 0), new DeliveryOccurrence(1, 0, 0, 10),
                new DeliveryOccurrence(2, 1, 1, 20)), List.of("payments.no-double-capture"));
        var report = execute(plan, ExecutionOptions.defaults());
        assertEquals(List.of(source.get(1), source.get(0), source.get(1)), transport.sent);
        assertSame(source.get(1), transport.sent.getFirst());
        assertEquals(List.of(0L, 10_000_000L, 20_000_000L),
                report.deliveries().stream().map(DeliveryResult::startedOffsetNanos).toList());
        assertEquals(ExecutionReport.Status.COMPLETED, report.status());
        assertSame(plan, report.plan());
        assertThrows(UnsupportedOperationException.class, () -> report.deliveries().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.plan().sourceEvents().clear());
        var mapper = JsonSupport.newMapper();
        assertEquals(report, mapper.readValue(mapper.writeValueAsBytes(report), ExecutionReport.class));
    }

    @Test
    void slowDeliveriesDoNotAddAnotherRelativeDelayOrRunInParallel() {
        transport.durationNanos = 15_000_000L;
        var report = execute(plan(0, 10, 20), ExecutionOptions.defaults());
        assertEquals(List.of(0L, 15_000_000L, 30_000_000L), starts(report));
        assertEquals(45_000_000L, report.elapsedNanos());
        assertTrue(clock.sleeps.isEmpty());
    }

    @Test
    void zeroOffsetsNeverSleep() {
        var report = execute(plan(0, 0, 0), ExecutionOptions.defaults());
        assertEquals(List.of(0L, 0L, 0L), starts(report));
        assertTrue(clock.sleeps.isEmpty());
    }

    @Test
    void rechecksMonotonicClockAfterEarlyWakeups() {
        clock.wakeStep = 2_000_000L;
        var report = execute(plan(0, 10), ExecutionOptions.defaults());
        assertEquals(List.of(0L, 10_000_000L), starts(report));
        assertEquals(5, clock.sleeps.size());
    }

    @Test
    void recordsOversleepRatherThanPretendingDeliveryWasOnTime() {
        clock.oversleep = 7_000_000L;
        var report = execute(plan(0, 10, 15), ExecutionOptions.defaults());
        assertEquals(List.of(0L, 17_000_000L, 17_000_000L), starts(report));
    }

    @Test
    void supportsSignedNanoTimeCounterWrapping() {
        clock.now = Long.MAX_VALUE - 5;
        var report = execute(plan(0, 10), ExecutionOptions.defaults());
        assertEquals(List.of(0L, 10_000_000L), starts(report));
    }

    @Test
    void waitingStopsAtOverallDeadlineAndReportsEverySkippedOccurrence() {
        var report = execute(plan(0, 100, 200), options(50, 10_000));
        assertEquals(ExecutionReport.Status.TIMED_OUT, report.status());
        assertEquals(List.of(DeliveryOutcome.SUCCESS, DeliveryOutcome.NOT_ATTEMPTED, DeliveryOutcome.NOT_ATTEMPTED), outcomes(report));
        assertEquals(50_000_000L, report.elapsedNanos());
        assertNull(report.deliveries().get(1).startedOffsetNanos());
        assertEquals(1, transport.sent.size());
    }

    @Test
    void capsRequestBudgetByRemainingOverallTime() {
        var report = execute(plan(0, 40), options(50, 10_000));
        assertEquals(List.of(Duration.ofMillis(50), Duration.ofMillis(10)), transport.budgets);
        assertEquals(ExecutionReport.Status.COMPLETED, report.status());
    }

    @Test
    void requestTimeoutIsIndependentOfOverallBudget() {
        var options = new ExecutionOptions(Duration.ofMillis(5), Duration.ofMillis(20), Duration.ofMillis(100), 8192, 10);
        execute(plan(0, 40), options);
        assertEquals(List.of(Duration.ofMillis(20), Duration.ofMillis(20)), transport.budgets);
    }

    @Test
    void responseAfterDeadlineKeepsKnownOutcomeAndStopsFurtherDelivery() {
        transport.durationNanos = 60_000_000L;
        var report = execute(plan(0, 0), options(50, 10));
        assertEquals(ExecutionReport.Status.TIMED_OUT, report.status());
        assertEquals(List.of(DeliveryOutcome.SUCCESS, DeliveryOutcome.NOT_ATTEMPTED), outcomes(report));
        assertEquals(200, report.deliveries().getFirst().httpStatus());
    }

    @Test
    void httpRejectionsAreRecordedAndExecutionContinues() {
        transport.result = new TransportResult(DeliveryOutcome.HTTP_REJECTED, 409, "invalid transition", "HTTP 409");
        var report = execute(plan(0, 0), ExecutionOptions.defaults());
        assertEquals(ExecutionReport.Status.COMPLETED, report.status());
        assertEquals(List.of(DeliveryOutcome.HTTP_REJECTED, DeliveryOutcome.HTTP_REJECTED), outcomes(report));
        assertEquals("invalid transition", report.deliveries().getFirst().responseBody());
    }

    @Test
    void transportFailureStopsWithoutRetryingUncertainAttempt() {
        transport.result = new TransportResult(DeliveryOutcome.TRANSPORT_FAILURE, null, "", "connection lost");
        var report = execute(plan(0, 0, 0), ExecutionOptions.defaults());
        assertEquals(ExecutionReport.Status.TRANSPORT_FAILED, report.status());
        assertEquals(1, transport.sent.size());
        assertEquals(List.of(DeliveryOutcome.TRANSPORT_FAILURE, DeliveryOutcome.NOT_ATTEMPTED, DeliveryOutcome.NOT_ATTEMPTED), outcomes(report));
    }

    @Test
    void requestTimeoutStopsWithoutRetry() {
        transport.result = new TransportResult(DeliveryOutcome.TIMED_OUT, 200, "", "body timed out");
        var report = execute(plan(0, 0), ExecutionOptions.defaults());
        assertEquals(ExecutionReport.Status.TIMED_OUT, report.status());
        assertEquals(1, transport.sent.size());
        assertEquals(200, report.deliveries().getFirst().httpStatus());
    }

    @Test
    void preexistingInterruptionSendsNothingAndRemainsSet() {
        Thread.currentThread().interrupt();
        try {
            var report = execute(plan(0, 10), ExecutionOptions.defaults());
            assertEquals(ExecutionReport.Status.INTERRUPTED, report.status());
            assertTrue(transport.sent.isEmpty());
            assertTrue(outcomes(report).stream().allMatch(o -> o == DeliveryOutcome.NOT_ATTEMPTED));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void interruptionWhileWaitingLeavesCurrentOccurrenceUnattempted() {
        clock.interrupt = true;
        try {
            var report = execute(plan(0, 10, 20), ExecutionOptions.defaults());
            assertEquals(ExecutionReport.Status.INTERRUPTED, report.status());
            assertEquals(List.of(DeliveryOutcome.SUCCESS, DeliveryOutcome.NOT_ATTEMPTED, DeliveryOutcome.NOT_ATTEMPTED), outcomes(report));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void interruptionInFlightRecordsUnknownEffectAndSkipsRemainingOccurrences() {
        transport.interrupt = true;
        try {
            var report = execute(plan(0, 0), ExecutionOptions.defaults());
            assertEquals(ExecutionReport.Status.INTERRUPTED, report.status());
            assertEquals(List.of(DeliveryOutcome.INTERRUPTED, DeliveryOutcome.NOT_ATTEMPTED), outcomes(report));
            assertTrue(report.deliveries().getFirst().error().contains("unknown"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void unexpectedTransportExceptionStillProducesPartialReport() {
        transport.failure = new IllegalStateException("closed");
        var report = execute(plan(0, 0), ExecutionOptions.defaults());
        assertEquals(ExecutionReport.Status.TRANSPORT_FAILED, report.status());
        assertTrue(report.deliveries().getFirst().error().contains("closed"));
        assertEquals(1, transport.sent.size());
    }

    @Test
    void configuredDeliveryLimitRejectsWholePlanBeforeSending() {
        var report = execute(plan(0, 0, 0), options(50, 2));
        assertEquals(ExecutionReport.Status.LIMIT_REACHED, report.status());
        assertTrue(transport.sent.isEmpty());
        assertTrue(outcomes(report).stream().allMatch(o -> o == DeliveryOutcome.NOT_ATTEMPTED));
    }

    @Test
    void cumulativeResponseCaptureIsBounded() {
        transport.result = new TransportResult(DeliveryOutcome.SUCCESS, 200, "a".repeat(8192), null);
        var report = execute(plan(new long[200]), ExecutionOptions.defaults());
        assertEquals(ExecutionReport.Status.LIMIT_REACHED, report.status());
        assertEquals(128, transport.sent.size());
        assertEquals(200, report.deliveries().size());
        assertEquals(PlanExecutor.MAX_CAPTURED_RESPONSE_CHARS,
                report.deliveries().stream().mapToInt(d -> d.responseBody().length()).sum());
    }

    @Test
    void maximumPlanOffsetIsSafelyComparedToExecutionBudget() {
        long[] offsets = new long[1441];
        for (int i = 0; i < offsets.length; i++) offsets[i] = i * 60_000L;
        var report = execute(plan(offsets), options(1, 10_000));
        assertEquals(ExecutionReport.Status.TIMED_OUT, report.status());
        assertEquals(1, transport.sent.size());
        assertEquals(1_000_000L, report.elapsedNanos());
    }

    private ExecutionReport execute(ExecutionPlan plan, ExecutionOptions options) {
        return new PlanExecutor(clock).execute(plan, transport, options);
    }

    private static ExecutionOptions options(long millis, int limit) {
        return new ExecutionOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(millis), 8192, limit);
    }

    private static ExecutionPlan plan(long... offsets) {
        List<DeliveryOccurrence> deliveries = new ArrayList<>();
        for (int i = 0; i < offsets.length; i++) deliveries.add(new DeliveryOccurrence(i, i, 0, offsets[i]));
        return new ExecutionPlan("test", 42, "saved-test-version", new MutationConfig(false, 0, 60_000),
                events(offsets.length), deliveries, List.of("orders.consistent"));
    }

    private static List<Event> events(int count) {
        var events = new ArrayList<Event>();
        for (int i = 0; i < count; i++) events.add(new Event(new UUID(0, i), "order.created", Instant.EPOCH,
                Map.of("orderId", "fictional-" + i, "nested", Map.of("items", List.of("book")))));
        return events;
    }

    private static List<Long> starts(ExecutionReport report) {
        return report.deliveries().stream().map(DeliveryResult::startedOffsetNanos).toList();
    }

    private static List<DeliveryOutcome> outcomes(ExecutionReport report) {
        return report.deliveries().stream().map(DeliveryResult::outcome).toList();
    }

    private static final class FakeTiming implements ExecutionTiming {
        long now;
        long wakeStep = Long.MAX_VALUE;
        long oversleep;
        boolean interrupt;
        final List<Long> sleeps = new ArrayList<>();
        @Override public long nanoTime() { return now; }
        @Override public void sleepNanos(long nanos) throws InterruptedException {
            if (interrupt) throw new InterruptedException("test wait");
            sleeps.add(nanos);
            now += Math.min(nanos, wakeStep) + oversleep;
        }
    }

    private final class FakeTransport implements EventTransport {
        final List<Event> sent = new ArrayList<>();
        final List<Duration> budgets = new ArrayList<>();
        TransportResult result = OK;
        long durationNanos;
        boolean interrupt;
        RuntimeException failure;
        @Override public URI endpoint() { return URI.create("http://127.0.0.1:8080/events"); }
        @Override public TransportResult send(Event event, Duration timeout) throws InterruptedException {
            sent.add(event);
            budgets.add(timeout);
            clock.now += durationNanos;
            if (interrupt) throw new InterruptedException("test attempt");
            if (failure != null) throw failure;
            return result;
        }
    }
}

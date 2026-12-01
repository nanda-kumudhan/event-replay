package io.eventreplay.invariant;

import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.execution.*;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.scenario.MutationConfig;
import io.eventreplay.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InvariantExecutorTest {
    private final RecordingTransport transport = new RecordingTransport();
    private final ExecutionOptions options = ExecutionOptions.defaults();

    @Test
    void resolvesMultipleChecksAndPreservesOriginalExecutionAndPlan() throws Exception {
        var plan = plan("stock.valid", "totals.valid");
        var observed = new ArrayList<String>();
        var checks = List.of(check("stock.valid", InvariantStatus.PASS), check("totals.valid", InvariantStatus.PASS));
        var runner = new InvariantExecutor<>(new PlanExecutor(), new InvariantRegistry<>(checks), report -> {
            assertEquals(2, transport.attempts);
            assertSame(plan, report.plan());
            observed.add("inspected once");
            return "fictional state";
        });
        var report = runner.execute(plan, transport, options);
        assertEquals(InvariantStatus.PASS, report.status());
        assertEquals(1, observed.size());
        assertEquals(plan.invariants(), report.invariants().stream().map(InvariantResult::invariantId).toList());
        assertSame(plan, report.execution().plan());
        assertThrows(UnsupportedOperationException.class, () -> report.invariants().clear());
        var mapper = JsonSupport.newMapper();
        assertEquals(report, mapper.readValue(mapper.writeValueAsBytes(report), InvariantExecutionReport.class));
    }

    @Test
    void unknownLaterReferenceRejectsBeforeAnyDeliveryOrInspection() {
        var registry = new InvariantRegistry<>(List.of(check("stock.valid", InvariantStatus.PASS)));
        var runner = new InvariantExecutor<>(new PlanExecutor(), registry, report -> fail("must not inspect"));
        var error = assertThrows(IllegalArgumentException.class,
                () -> runner.execute(plan("stock.valid", "stock.typo"), transport, options));
        assertTrue(error.getMessage().contains("stock.typo"));
        assertEquals(0, transport.attempts);
    }

    @Test
    void violationTakesPrecedenceOverInconclusiveWithoutChangingFailureIdentity() {
        var report = run(List.of(check("stock.valid", InvariantStatus.INCONCLUSIVE), check("totals.valid", InvariantStatus.VIOLATION)), r -> "state");
        assertEquals(InvariantStatus.VIOLATION, report.status());
        assertEquals("totals.valid.rule-v1", report.invariants().get(1).failureClassification());
    }

    @Test
    void inconclusivePreventsOverallPass() {
        var report = run(List.of(check("stock.valid", InvariantStatus.PASS), check("totals.valid", InvariantStatus.INCONCLUSIVE)), r -> "state");
        assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
    }

    @Test
    void httpRejectionIsNotItselfABusinessViolation() {
        transport.result = new TransportResult(DeliveryOutcome.HTTP_REJECTED, 404, "missing prerequisite", "HTTP 404");
        var report = run(List.of(check("stock.valid", InvariantStatus.PASS)), r -> "valid observed state");
        assertEquals(InvariantStatus.PASS, report.status());
        assertEquals(DeliveryOutcome.HTTP_REJECTED, report.execution().deliveries().getFirst().outcome());
    }

    @Test
    void partialExecutionIsInconclusiveAndDoesNotInspectPotentiallyChangingState() {
        transport.result = new TransportResult(DeliveryOutcome.TRANSPORT_FAILURE, null, "", "uncertain delivery");
        var report = run(List.of(check("stock.valid", InvariantStatus.VIOLATION)), r -> fail("must not inspect partial state"));
        assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
        assertEquals("execution.incomplete", report.invariants().getFirst().failureClassification());
        assertEquals(DeliveryOutcome.NOT_ATTEMPTED, report.execution().deliveries().getLast().outcome());
    }

    @Test
    void unavailableOrNullInspectionCannotPass() {
        for (StateInspector<String> inspector : List.<StateInspector<String>>of(r -> { throw new IOException("offline"); }, r -> null)) {
            var report = run(List.of(check("stock.valid", InvariantStatus.PASS)), inspector);
            assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
            assertEquals("inspection.unavailable", report.invariants().getFirst().failureClassification());
        }
    }

    @Test
    void interruptedInspectionPreservesInterruptFlagAndReturnsInconclusive() {
        try {
            var report = run(List.of(check("stock.valid", InvariantStatus.PASS)), r -> { throw new InterruptedException(); });
            assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
            assertEquals("inspection.interrupted", report.invariants().getFirst().failureClassification());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void failingCheckCannotProduceMisleadingPass() {
        Invariant<String> broken = new Invariant<>() {
            public String id() { return "stock.valid"; }
            public String expectedBehaviour() { return "stock stays valid"; }
            public InvariantResult evaluate(String state) { throw new IllegalStateException("faulty check"); }
        };
        var report = run(List.of(broken), r -> "state");
        assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
        assertEquals("evaluation.failed", report.invariants().getFirst().failureClassification());
    }

    @Test
    void registryRejectsDuplicateAndInvalidRegistrationAndFreezesInputCollection() {
        var check = check("stock.valid", InvariantStatus.PASS);
        assertThrows(IllegalArgumentException.class, () -> new InvariantRegistry<>(List.of(check, check)));
        assertThrows(IllegalArgumentException.class, () -> new InvariantRegistry<>(List.of(check("run(java)", InvariantStatus.PASS))));
        var list = new ArrayList<>(List.of(check));
        var registry = new InvariantRegistry<>(list);
        list.clear();
        assertEquals(List.of(check), registry.resolve(List.of("stock.valid")));
    }

    @Test
    void evidenceIsImmutableAndFailureClassificationIsRequiredOnlyForFailures() {
        var evidence = new LinkedHashMap<>(Map.of("amount", "12.50"));
        var result = new InvariantResult("totals.valid", InvariantStatus.VIOLATION, "exceeds total", "total is bounded", evidence, "totals.exceeded.v1");
        evidence.put("amount", "25.00");
        assertEquals("12.50", result.evidence().get("amount"));
        assertThrows(UnsupportedOperationException.class, () -> result.evidence().clear());
        assertThrows(IllegalArgumentException.class, () -> new InvariantResult("totals.valid", InvariantStatus.VIOLATION, "bad", "valid", Map.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new InvariantResult("totals.valid", InvariantStatus.PASS, "ok", "valid", Map.of(), "failure"));
    }

    private InvariantExecutionReport run(List<Invariant<String>> checks, StateInspector<String> inspector) {
        return new InvariantExecutor<>(new PlanExecutor(), new InvariantRegistry<>(checks), inspector)
                .execute(plan(checks.stream().map(Invariant::id).toArray(String[]::new)), transport, options);
    }

    private static Invariant<String> check(String id, InvariantStatus status) {
        return new Invariant<>() {
            public String id() { return id; }
            public String expectedBehaviour() { return "fictional business rule holds"; }
            public InvariantResult evaluate(String state) {
                return new InvariantResult(id, status, "observed " + state, expectedBehaviour(), Map.of("state", state),
                        status == InvariantStatus.PASS ? null : id + ".rule-v1");
            }
        };
    }

    private static ExecutionPlan plan(String... references) {
        return new SequenceGenerator().generate(new Scenario("generic", 1, OrderEventsExample.events(),
                new MutationConfig(false, 0, 0), List.of(references)));
    }

    private static class RecordingTransport implements EventTransport {
        int attempts;
        TransportResult result = new TransportResult(DeliveryOutcome.SUCCESS, 200, "ok", null);
        public URI endpoint() { return URI.create("http://127.0.0.1:8080/events"); }
        public TransportResult send(Event event, Duration timeout) { attempts++; return result; }
    }
}

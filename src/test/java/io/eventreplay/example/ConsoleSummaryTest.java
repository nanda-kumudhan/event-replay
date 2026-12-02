package io.eventreplay.example;

import io.eventreplay.execution.DeliveryOutcome;
import io.eventreplay.execution.DeliveryResult;
import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.invariant.InvariantExecutionReport;
import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.reduction.CandidateResult;
import io.eventreplay.reduction.FailureSignature;
import io.eventreplay.reduction.ReductionOptions;
import io.eventreplay.reduction.SequenceReducer;
import io.eventreplay.scenario.ScenarioLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConsoleSummaryTest {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream output = new PrintStream(bytes, true, StandardCharsets.UTF_8);

    @Test
    void reportsActualPlanCounts() throws Exception {
        ConsoleSummary.plan(plan(), output);
        assertTrue(text().contains("seed=42  events=2  deliveries=3  checks=2"));
    }

    @Test
    void separatesAttemptedSuccessfulAndUnattemptedDeliveries() throws Exception {
        var plan = plan();
        var deliveries = List.of(
                new DeliveryResult(plan.deliveries().get(0), DeliveryOutcome.SUCCESS, 200, 0L, 10L, "", null),
                new DeliveryResult(plan.deliveries().get(1), DeliveryOutcome.TRANSPORT_FAILURE, null, 10L, 20L, "", "connection closed"),
                new DeliveryResult(plan.deliveries().get(2), DeliveryOutcome.NOT_ATTEMPTED, null, null, null, "", null));
        ConsoleSummary.execution(new ExecutionReport(plan, URI.create("http://127.0.0.1/events"),
                ExecutionOptions.defaults(), ExecutionReport.Status.TRANSPORT_FAILED, 20L, deliveries, "connection closed"), output);
        assertTrue(text().contains("TRANSPORT_FAILED  attempted=2/3  succeeded=1"));
        assertTrue(text().contains("delivery 2: NOT_ATTEMPTED"));
        assertFalse(text().contains("PASS"));
    }

    @Test
    void completedHttpRejectionsAreNotReportedAsSuccessfulDeliveries() throws Exception {
        var plan = plan();
        var deliveries = plan.deliveries().stream().map(d -> new DeliveryResult(d, DeliveryOutcome.HTTP_REJECTED,
                409, d.position() * 10L, (d.position() + 1) * 10L, "conflict", null)).toList();
        ConsoleSummary.execution(new ExecutionReport(plan, URI.create("http://127.0.0.1/events"), ExecutionOptions.defaults(),
                ExecutionReport.Status.COMPLETED, 30L, deliveries, null), output);
        assertTrue(text().contains("COMPLETED  attempted=3/3  succeeded=0  HTTP-rejected=3"));
        assertTrue(text().contains("delivery 0: HTTP_REJECTED (HTTP 409)"));
        assertFalse(text().contains("PASS"));
    }

    @ParameterizedTest
    @EnumSource(InvariantStatus.class)
    void preservesPassViolationAndInconclusiveWithoutTerminalControlInjection(InvariantStatus status) throws Exception {
        var plan = plan();
        var results = plan.invariants().stream().map(id -> new InvariantResult(id, status,
                "observed\nstate\u001b[31m", "consistent payment state", Map.of(),
                status == InvariantStatus.PASS ? null : "fixture.rule.v1")).toList();
        ConsoleSummary.invariants(new InvariantExecutionReport(execution(plan), results, status), output);
        assertTrue(text().contains("CHECKS   " + status));
        assertFalse(text().contains("observed\nstate"));
        assertFalse(text().contains("\u001b"));
        assertEquals(status != InvariantStatus.PASS, text().contains("expected:"));
    }

    @Test
    void doesNotPresentAnUnconfirmedReductionAsASuccessfulReproducer() throws Exception {
        var report = new SequenceReducer().reduce(plan(), new FailureSignature("payments.no-double-capture", "fixture.rule.v1", Map.of()),
                (candidate, budget) -> CandidateResult.inconclusive("fixture state unavailable"), ReductionOptions.defaults());
        ConsoleSummary.reduction(report, output);
        assertTrue(text().contains("ORIGINAL_INCONCLUSIVE"));
        assertTrue(text().contains("No confirmed reproducer"));
        assertTrue(text().contains("minimality: unverified"));
        assertFalse(text().contains("% removed"));
    }

    private static ExecutionPlan plan() throws Exception {
        return new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment.yaml")));
    }

    private static ExecutionReport execution(ExecutionPlan plan) {
        var deliveries = new ArrayList<DeliveryResult>();
        for (int i = 0; i < plan.deliveries().size(); i++) deliveries.add(new DeliveryResult(plan.deliveries().get(i),
                DeliveryOutcome.SUCCESS, 200, i * 10L, (i + 1) * 10L, "", null));
        return new ExecutionReport(plan, URI.create("http://127.0.0.1/events"), ExecutionOptions.defaults(),
                ExecutionReport.Status.COMPLETED, plan.deliveries().size() * 10L, deliveries, null);
    }

    private String text() { return bytes.toString(StandardCharsets.UTF_8); }
}

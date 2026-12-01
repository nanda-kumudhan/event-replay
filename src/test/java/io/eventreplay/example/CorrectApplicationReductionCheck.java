package io.eventreplay.example;

import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.orders.FailureReductionExample;
import io.eventreplay.example.orders.InspectionOptions;
import io.eventreplay.example.orders.OrderInvariants;
import io.eventreplay.example.orders.OrderServiceInspector;
import io.eventreplay.example.orders.OrderServiceState;
import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.HttpEventTransport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.invariant.InvariantExecutor;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.invariant.StateInspector;
import io.eventreplay.reduction.CandidateEvaluator;
import io.eventreplay.reduction.CandidateResult;
import io.eventreplay.reduction.ReductionOptions;
import io.eventreplay.reduction.ReductionReport;
import io.eventreplay.reduction.SequenceReducer;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Live check only: caller starts the correct packaged application on a fresh disposable database. */
public final class CorrectApplicationReductionCheck {
    private CorrectApplicationReductionCheck() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("usage: CorrectApplicationReductionCheck <plan.json> <local-origin/> <report.json>");
        var plan = PlanExecutionExample.readPlan(Path.of(args[0]));
        URI origin = URI.create(args[1]);
        int[] calls = {0};
        CandidateEvaluator evaluator = (candidate, budget) -> {
            // This verifier expects a passing original. Refuse a second call rather than reusing changed state.
            if (++calls[0] != 1) throw new IllegalStateException("another candidate would require a fresh database");
            long start = System.nanoTime();
            try (var transport = new HttpEventTransport(origin.resolve("events"), ExecutionOptions.defaults())) {
                StateInspector<OrderServiceState> inspect = execution -> {
                    var defaults = InspectionOptions.defaults();
                    try (var inspector = new OrderServiceInspector(origin, new InspectionOptions(defaults.connectionTimeout(),
                            defaults.requestTimeout(), remaining(start, budget), defaults.maxEntities(), defaults.maxResponseBytes()))) {
                        return inspector.inspect(execution);
                    }
                };
                var defaults = ExecutionOptions.defaults();
                var options = new ExecutionOptions(defaults.connectionTimeout(), defaults.requestTimeout(), remaining(start, budget),
                        defaults.maxResponseBytes(), defaults.maxDeliveries());
                var report = new InvariantExecutor<>(new PlanExecutor(), OrderInvariants.registry(), inspect).execute(candidate, transport, options);
                return CandidateResult.from(report, FailureReductionExample.TARGET);
            }
        };
        var reduction = new SequenceReducer().reduce(plan, FailureReductionExample.TARGET, evaluator, ReductionOptions.defaults());
        if (reduction.termination() != ReductionReport.Termination.ORIGINAL_NOT_REPRODUCED || reduction.reproducer() != null
                || reduction.originalEvidence().report() == null || reduction.originalEvidence().report().status() != InvariantStatus.PASS || calls[0] != 1) {
            throw new IllegalStateException("correct application did not establish a passing original: " + reduction.termination());
        }
        Path output = Path.of(args[2]); Files.createDirectories(output.toAbsolutePath().getParent());
        JsonSupport.newMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(), reduction);
        System.out.println("correct application: PASS; target not reproduced; no failing reproducer; " + plan.deliveries().size() + " deliveries");
    }
    private static Duration remaining(long start, Duration budget) {
        long remaining = budget.toNanos() - (System.nanoTime() - start);
        if (remaining <= 0) throw new IllegalStateException("candidate budget expired");
        return Duration.ofNanos(remaining);
    }
}

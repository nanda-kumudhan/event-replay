package io.eventreplay.example.orders;

import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.HttpEventTransport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.invariant.InvariantExecutor;
import io.eventreplay.invariant.StateInspector;
import io.eventreplay.reduction.CandidateEvaluator;
import io.eventreplay.reduction.CandidateResult;
import io.eventreplay.reduction.FailureSignature;

import java.time.Duration;

/** Fresh, explicitly faulty local service per call. No database, shared state or normal-application changes. */
public final class FaultyCandidateEvaluator implements CandidateEvaluator {
    private final FailureSignature target;
    private int freshFixtures;

    public FaultyCandidateEvaluator(FailureSignature target) { this.target = target; }
    public int freshFixtures() { return freshFixtures; }
    @Override public Context cacheContext() {
        return new Context("empty maps: orders, payments and accepted events", "duplicate-capture-fixture-v2; sequential-http; bounded-defaults");
    }

    @Override public CandidateResult evaluate(ExecutionPlan candidate, Duration budget) throws Exception {
        long start = System.nanoTime();
        try (var fixture = new FaultyOrderServiceFixture(FaultyOrderServiceFixture.Fault.DUPLICATE_CAPTURE)) {
            freshFixtures++;
            if (!fixture.isEmpty()) throw new IllegalStateException("fixture state must be empty");
            var defaults = ExecutionOptions.defaults();
            try (var transport = new HttpEventTransport(fixture.origin().resolve("events"), defaults)) {
                StateInspector<OrderServiceState> inspect = execution -> {
                    var inspection = InspectionOptions.defaults();
                    try (var inspector = new OrderServiceInspector(fixture.origin(), new InspectionOptions(
                            inspection.connectionTimeout(), inspection.requestTimeout(), remaining(start, budget),
                            inspection.maxEntities(), inspection.maxResponseBytes()))) {
                        return inspector.inspect(execution);
                    }
                };
                var options = new ExecutionOptions(defaults.connectionTimeout(), defaults.requestTimeout(), remaining(start, budget),
                        defaults.maxResponseBytes(), defaults.maxDeliveries());
                var report = new InvariantExecutor<>(new PlanExecutor(), OrderInvariants.registry(), inspect).execute(candidate, transport, options);
                return CandidateResult.from(report, target);
            }
        }
    }

    private static Duration remaining(long start, Duration budget) {
        long remaining = budget.toNanos() - (System.nanoTime() - start);
        if (remaining <= 0) throw new IllegalStateException("candidate budget expired during fixture setup or execution");
        return Duration.ofNanos(remaining);
    }
}

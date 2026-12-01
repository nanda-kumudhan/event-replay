package io.eventreplay.invariant;

import io.eventreplay.execution.EventTransport;
import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.generation.ExecutionPlan;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Resolve → execute unchanged plan → inspect once → evaluate the same observation for every check. */
public final class InvariantExecutor<S> {
    private final PlanExecutor executor;
    private final InvariantRegistry<S> registry;
    private final StateInspector<S> inspector;

    public InvariantExecutor(PlanExecutor executor, InvariantRegistry<S> registry, StateInspector<S> inspector) {
        this.executor = Objects.requireNonNull(executor);
        this.registry = Objects.requireNonNull(registry);
        this.inspector = Objects.requireNonNull(inspector);
    }

    public InvariantExecutionReport execute(ExecutionPlan plan, EventTransport transport, ExecutionOptions options) {
        var checks = registry.resolve(plan.invariants());
        var execution = executor.execute(plan, transport, options);
        if (execution.status() != ExecutionReport.Status.COMPLETED) {
            return unavailable(execution, checks, "execution.incomplete", "final-state checking requires completed delivery",
                    Map.of("executionStatus", execution.status().name()));
        }
        S state;
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            state = Objects.requireNonNull(inspector.inspect(execution), "inspector returned no state");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return unavailable(execution, checks, "inspection.interrupted", "state inspection interrupted", Map.of());
        } catch (IOException | RuntimeException exception) {
            return unavailable(execution, checks, "inspection.unavailable", "could not inspect application state",
                    Map.of("errorType", exception.getClass().getSimpleName()));
        }
        var results = new ArrayList<InvariantResult>();
        for (var check : checks) {
            try {
                var result = check.evaluate(state);
                if (!check.id().equals(result.invariantId())) throw new IllegalStateException("invariant returned a different identifier");
                results.add(result);
            } catch (RuntimeException exception) {
                results.add(new InvariantResult(check.id(), InvariantStatus.INCONCLUSIVE, "invariant evaluation failed",
                        check.expectedBehaviour(), Map.of("errorType", exception.getClass().getSimpleName()), "evaluation.failed"));
            }
        }
        return new InvariantExecutionReport(execution, results, InvariantExecutionReport.overall(execution, results));
    }

    private InvariantExecutionReport unavailable(ExecutionReport execution, List<Invariant<S>> checks,
                                                String classification, String explanation, Map<String, String> evidence) {
        var results = checks.stream().map(check -> new InvariantResult(check.id(), InvariantStatus.INCONCLUSIVE,
                explanation, check.expectedBehaviour(), evidence, classification)).toList();
        return new InvariantExecutionReport(execution, results, InvariantExecutionReport.overall(execution, results));
    }
}

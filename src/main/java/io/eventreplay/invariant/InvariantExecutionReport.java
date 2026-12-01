package io.eventreplay.invariant;

import io.eventreplay.execution.ExecutionReport;
import java.util.List;
import java.util.Objects;

public record InvariantExecutionReport(ExecutionReport execution, List<InvariantResult> invariants,
                                       InvariantStatus status) {
    public InvariantExecutionReport {
        Objects.requireNonNull(execution, "execution is required");
        invariants = List.copyOf(invariants);
        if (!invariants.stream().map(InvariantResult::invariantId).toList().equals(execution.plan().invariants())) {
            throw new IllegalArgumentException("results must match the requested invariant references in order");
        }
        if (status != overall(execution, invariants)) throw new IllegalArgumentException("incorrect overall invariant status");
    }

    static InvariantStatus overall(ExecutionReport execution, List<InvariantResult> results) {
        if (execution.status() != ExecutionReport.Status.COMPLETED || results.isEmpty()) return InvariantStatus.INCONCLUSIVE;
        if (results.stream().anyMatch(r -> r.status() == InvariantStatus.VIOLATION)) return InvariantStatus.VIOLATION;
        if (results.stream().anyMatch(r -> r.status() == InvariantStatus.INCONCLUSIVE)) return InvariantStatus.INCONCLUSIVE;
        return InvariantStatus.PASS;
    }
}

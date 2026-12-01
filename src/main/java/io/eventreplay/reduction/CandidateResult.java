package io.eventreplay.reduction;

import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.execution.DeliveryOutcome;
import io.eventreplay.invariant.InvariantExecutionReport;
import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;

import java.util.Objects;

public record CandidateResult(Outcome outcome, InvariantResult evidence, InvariantExecutionReport report, String detail) {
    public enum Outcome { REPRODUCED, NOT_REPRODUCED, INCONCLUSIVE }

    public CandidateResult {
        Objects.requireNonNull(outcome); Objects.requireNonNull(detail);
        if (outcome == Outcome.REPRODUCED && (evidence == null || evidence.status() != InvariantStatus.VIOLATION)) {
            throw new IllegalArgumentException("reproduction requires confirmed violation evidence");
        }
    }

    public static CandidateResult from(InvariantExecutionReport report, FailureSignature target) {
        if (report.execution().status() != ExecutionReport.Status.COMPLETED || report.execution().deliveries().stream()
                .anyMatch(d -> d.outcome() != DeliveryOutcome.SUCCESS && d.outcome() != DeliveryOutcome.HTTP_REJECTED)) {
            return new CandidateResult(Outcome.INCONCLUSIVE, null, report, "incomplete execution");
        }
        var results = report.invariants().stream().filter(r -> r.invariantId().equals(target.invariantId())).toList();
        for (var result : results) {
            if (target.matches(result)) return new CandidateResult(Outcome.REPRODUCED, result, report, "selected target confirmed");
        }
        boolean unavailable = results.isEmpty() || results.stream().anyMatch(r -> r.status() == InvariantStatus.INCONCLUSIVE
                || r.status() == InvariantStatus.VIOLATION && r.failureClassification().equals(target.failureClassification())
                && !r.evidence().keySet().containsAll(target.affectedEntities().keySet()));
        return new CandidateResult(unavailable ? Outcome.INCONCLUSIVE : Outcome.NOT_REPRODUCED,
                results.isEmpty() ? null : results.getFirst(), report, unavailable ? "target evidence unavailable" : "selected target not confirmed");
    }

    public static CandidateResult inconclusive(String detail) { return new CandidateResult(Outcome.INCONCLUSIVE, null, null, detail); }
}

package io.eventreplay.reduction;

import io.eventreplay.generation.ExecutionPlan;
import java.util.List;
import java.util.Objects;

/** Reproducer is null when no target failure was confirmed; historical evidence is retained on interrupted verification. */
public record ReductionReport(ExecutionPlan originalPlan, FailureSignature target, ExecutionPlan reproducer,
                              List<Integer> retainedPositions, int originalDeliveryCount, Integer reducedDeliveryCount,
                              Double reductionPercentage, int candidateEvaluations, int confirmedCandidates,
                              int rejectedCandidates, int inconclusiveCandidates, int cacheHits, long elapsedNanos,
                              Termination termination, Minimality minimality, Verification finalVerification,
                              List<RemovalCheck> singleRemovals, CandidateResult originalEvidence, CandidateResult finalEvidence) {
    public enum Termination { SEARCH_COMPLETE, EVALUATION_LIMIT, RUNTIME_LIMIT, INTERRUPTED, CANCELLED,
        ORIGINAL_NOT_REPRODUCED, ORIGINAL_INCONCLUSIVE, UNSTABLE, FINAL_INCONCLUSIVE, CONTEXT_CHANGED }
    public enum Minimality { ONE_MINIMAL_FIXED_TIMING, UNVERIFIED }
    public enum Verification { NOT_RUN, NOT_REQUESTED, VERIFIED, INCONCLUSIVE, UNSTABLE }
    public record RemovalCheck(int originalPosition, CandidateResult.Outcome outcome, boolean cached) {
        public RemovalCheck { if (originalPosition < 0) throw new IllegalArgumentException("invalid original position"); Objects.requireNonNull(outcome); }
    }

    public ReductionReport {
        Objects.requireNonNull(originalPlan); Objects.requireNonNull(target); Objects.requireNonNull(termination);
        Objects.requireNonNull(minimality); Objects.requireNonNull(finalVerification);
        retainedPositions = List.copyOf(retainedPositions); singleRemovals = List.copyOf(singleRemovals);
        if (candidateEvaluations < 0 || confirmedCandidates < 0 || rejectedCandidates < 0 || inconclusiveCandidates < 0
                || cacheHits < 0 || elapsedNanos < 0 || candidateEvaluations != confirmedCandidates + rejectedCandidates + inconclusiveCandidates
                || originalDeliveryCount != originalPlan.deliveries().size()) throw new IllegalArgumentException("invalid reduction counters");
        if (reproducer == null) {
            if (!retainedPositions.isEmpty() || reducedDeliveryCount != null || reductionPercentage != null || finalEvidence != null
                    || minimality != Minimality.UNVERIFIED) throw new IllegalArgumentException("unconfirmed runs have no reproducer");
        } else {
            if (finalEvidence == null || !target.matches(finalEvidence.evidence()) || finalEvidence.outcome() != CandidateResult.Outcome.REPRODUCED
                    || reducedDeliveryCount == null || reducedDeliveryCount != retainedPositions.size()
                    || reducedDeliveryCount != reproducer.deliveries().size()
                    || !reproducer.equals(originalPlan.retaining(retainedPositions)) && !reproducer.equals(originalPlan)) {
                throw new IllegalArgumentException("reproducer must be a confirmed ordered subset of the original");
            }
            double expected = originalDeliveryCount == 0 ? 0 : 100.0 * (originalDeliveryCount - reducedDeliveryCount) / originalDeliveryCount;
            if (reductionPercentage == null || Double.compare(reductionPercentage, expected) != 0) throw new IllegalArgumentException("incorrect reduction percentage");
        }
        if (minimality == Minimality.ONE_MINIMAL_FIXED_TIMING && (termination != Termination.SEARCH_COMPLETE
                || finalVerification == Verification.INCONCLUSIVE || finalVerification == Verification.UNSTABLE
                || !singleRemovals.stream().map(RemovalCheck::originalPosition).toList().equals(retainedPositions)
                || singleRemovals.stream().anyMatch(r -> r.outcome() != CandidateResult.Outcome.NOT_REPRODUCED))) {
            throw new IllegalArgumentException("1-minimality requires every single removal to be conclusively rejected");
        }
    }
}

package io.eventreplay.reduction;

import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.generation.DeliveryOccurrence;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.scenario.MutationConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;

import static io.eventreplay.reduction.CandidateResult.Outcome.*;
import static io.eventreplay.reduction.ReductionReport.*;
import static org.junit.jupiter.api.Assertions.*;

class SequenceReducerTest {
    private static final InvariantResult FAILURE = new InvariantResult("payments.bounded", InvariantStatus.VIOLATION,
            "too much capture", "bounded", Map.of("paymentId", "p1", "amount", "25.00"), "payments.exceeded.v1");
    private static final FailureSignature TARGET = FailureSignature.from(FAILURE, List.of("paymentId"));
    private static final CandidateResult YES = new CandidateResult(REPRODUCED, FAILURE, null, "target");
    private static final CandidateResult NO = new CandidateResult(NOT_REPRODUCED, null, null, "not the target");
    private final Clock clock = new Clock();
    private final Fake evaluator = new Fake();
    private final SequenceReducer reducer = new SequenceReducer(clock, () -> false);

    @Test
    void removesIrrelevantEventsButKeepsEveryRequiredPrerequisiteAndOrder() throws Exception {
        var input = plan(10);
        evaluator.behaviour = p -> sources(p).containsAll(Set.of(2, 5, 8)) ? YES : NO;
        var report = reducer.reduce(input, TARGET, evaluator, options(200));
        assertEquals(List.of(2, 5, 8), report.retainedPositions());
        assertEquals(70.0, report.reductionPercentage());
        assertEquals(Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
        assertEquals(Verification.VERIFIED, report.finalVerification());
        assertEquals(3, report.singleRemovals().size());
        assertTrue(report.singleRemovals().stream().allMatch(r -> r.outcome() == NOT_REPRODUCED));
        assertEquals(10, input.deliveries().size());
        for (var delivery : report.reproducer().deliveries()) {
            assertSame(input.sourceEvents().get(delivery.sourceEventIndex()), report.reproducer().sourceEvents().get(delivery.sourceEventIndex()));
            assertEquals(delivery.sourceEventIndex() * 10L, delivery.offsetMillis());
        }
        assertThrows(UnsupportedOperationException.class, () -> report.retainedPositions().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.singleRemovals().clear());
        var mapper = JsonSupport.newMapper();
        assertEquals(report, mapper.readValue(mapper.writeValueAsBytes(report), ReductionReport.class));
    }

    @Test
    void distinguishesDuplicateOccurrencesWithoutChangingEventIdentitiesOrPayloads() {
        var base = plan(3);
        var input = new ExecutionPlan("duplicates", 1, "saved", new MutationConfig(false, 2, 10), base.sourceEvents(),
                List.of(new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 10), new DeliveryOccurrence(2, 2, 0, 20),
                        new DeliveryOccurrence(3, 1, 1, 30), new DeliveryOccurrence(4, 1, 2, 40)), base.invariants());
        evaluator.behaviour = p -> p.deliveries().stream().filter(d -> d.sourceEventIndex() == 1).count() >= 2 ? YES : NO;
        var report = reducer.reduce(input, TARGET, evaluator, options(200));
        assertEquals(2, report.reducedDeliveryCount());
        assertEquals(List.of(1, 1), report.reproducer().deliveries().stream().map(DeliveryOccurrence::sourceEventIndex).toList());
        assertNotEquals(report.reproducer().deliveries().getFirst().occurrence(), report.reproducer().deliveries().getLast().occurrence());
        assertEquals(input.sourceEvents(), report.reproducer().sourceEvents());
    }

    @Test
    void neverAcceptsADifferentRuleOrEntityEvenWhenEvaluatorClaimsReproduction() {
        var different = new InvariantResult(FAILURE.invariantId(), InvariantStatus.VIOLATION, "other", "bounded",
                Map.of("paymentId", "p2"), FAILURE.failureClassification());
        evaluator.behaviour = p -> p.deliveries().size() == 4 ? YES : new CandidateResult(REPRODUCED, different, null, "different entity");
        var report = reducer.reduce(plan(4), TARGET, evaluator, options(200));
        assertEquals(4, report.reducedDeliveryCount());
        assertEquals(Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
        assertTrue(report.rejectedCandidates() > 0);
    }

    @Test
    void nonFailingOriginalReturnsNoFabricatedReproducer() {
        evaluator.behaviour = p -> NO;
        var report = reducer.reduce(plan(3), TARGET, evaluator, options(100));
        assertEquals(Termination.ORIGINAL_NOT_REPRODUCED, report.termination());
        assertNull(report.reproducer()); assertNull(report.reducedDeliveryCount()); assertNull(report.reductionPercentage());
        assertEquals(1, report.candidateEvaluations());
    }

    @Test
    void inconclusiveOriginalStopsWithoutReduction() {
        evaluator.behaviour = p -> CandidateResult.inconclusive("offline");
        var report = reducer.reduce(plan(3), TARGET, evaluator, options(100));
        assertEquals(Termination.ORIGINAL_INCONCLUSIVE, report.termination());
        assertNull(report.reproducer());
    }

    @Test
    void inconclusiveCandidatesAreNotAcceptedOrCachedAndPreventMinimalityClaims() {
        evaluator.behaviour = p -> p.deliveries().size() == 3 ? YES : CandidateResult.inconclusive("unavailable");
        var report = reducer.reduce(plan(3), TARGET, evaluator, options(100));
        assertEquals(3, report.reducedDeliveryCount());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
        assertTrue(report.inconclusiveCandidates() >= 3);
        assertEquals(0, report.cacheHits());
        assertTrue(evaluator.inputs.stream().filter(p -> p.deliveries().size() == 2).count() > 3);
    }

    @Test
    void emptyCandidateCanReproduceAnInitialStateFailure() {
        evaluator.behaviour = p -> YES;
        var report = reducer.reduce(plan(4), TARGET, evaluator, options(100));
        assertTrue(report.reproducer().deliveries().isEmpty());
        assertEquals(100.0, report.reductionPercentage());
        assertEquals(Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
        assertTrue(report.singleRemovals().isEmpty());
    }

    @Test
    void singleEventRequiresAnActualEmptyCandidateCheck() {
        evaluator.behaviour = p -> p.deliveries().isEmpty() ? NO : YES;
        var report = reducer.reduce(plan(1), TARGET, evaluator, options(20));
        assertEquals(1, report.reducedDeliveryCount());
        assertEquals(1, report.singleRemovals().size());
        assertTrue(evaluator.inputs.stream().anyMatch(p -> p.deliveries().isEmpty()));
    }

    @Test
    void reducedEmptyInputCanBeVerifiedWithoutGeneratingANewScenario() {
        evaluator.behaviour = p -> YES;
        var report = reducer.reduce(plan(1).retaining(List.of()), TARGET, evaluator, options(20));
        assertEquals(0, report.originalDeliveryCount());
        assertEquals(0.0, report.reductionPercentage());
        assertEquals(Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
    }

    @Test
    void deterministicEvaluatorProducesIdenticalReductionAndCounts() {
        evaluator.behaviour = p -> sources(p).contains(3) ? YES : NO;
        var first = reducer.reduce(plan(8), TARGET, evaluator, options(200));
        var second = reducer.reduce(plan(8), TARGET, evaluator, options(200));
        assertEquals(first, second);
    }

    @Test
    void conclusiveCacheIsLocalToRunAndFinalVerificationsBypassIt() {
        evaluator.behaviour = p -> p.deliveries().size() >= 3 ? YES : NO;
        var first = reducer.reduce(plan(6), TARGET, evaluator, options(200));
        assertTrue(first.cacheHits() > 0);
        long finalRuns = evaluator.inputs.stream().filter(p -> p.equals(first.reproducer())).count();
        assertTrue(finalRuns >= 3, "initial discovery plus two independent final runs");
        int calls = evaluator.inputs.size();
        var second = reducer.reduce(plan(6), TARGET, evaluator, options(200));
        assertEquals(first.candidateEvaluations(), evaluator.inputs.size() - calls);
        assertEquals(first.cacheHits(), second.cacheHits());
    }

    @Test
    void absentCacheContextDisablesReuse() {
        evaluator.context = null;
        evaluator.behaviour = p -> p.deliveries().size() >= 3 ? YES : NO;
        var report = reducer.reduce(plan(6), TARGET, evaluator, options(200));
        assertEquals(0, report.cacheHits());
    }

    @Test
    void contextChangesStopReductionBeforeAcceptingNonEquivalentState() {
        evaluator.behaviour = p -> {
            if (evaluator.inputs.size() > 2) evaluator.context = new CandidateEvaluator.Context("different state", "same configuration");
            return YES;
        };
        var report = reducer.reduce(plan(8), TARGET, evaluator, options(200));
        assertEquals(Termination.CONTEXT_CHANGED, report.termination());
        assertEquals(8, report.reducedDeliveryCount());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void evaluationBudgetPreservesBestConfirmedSmallerCandidate() {
        evaluator.behaviour = p -> YES;
        var report = reducer.reduce(plan(8), TARGET, evaluator, options(3));
        assertEquals(Termination.EVALUATION_LIMIT, report.termination());
        assertEquals(4, report.reducedDeliveryCount());
        assertEquals(3, report.candidateEvaluations());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void totalRuntimeBudgetUsesInjectedClockAndRetainsEarlierConfirmation() {
        evaluator.duration = 10;
        evaluator.behaviour = p -> YES;
        var limits = new ReductionOptions(100, Duration.ofNanos(35), Duration.ofNanos(20), 2, 2);
        var report = reducer.reduce(plan(8), TARGET, evaluator, limits);
        assertEquals(Termination.RUNTIME_LIMIT, report.termination());
        assertEquals(4, report.reducedDeliveryCount());
        assertEquals(Duration.ofNanos(5), evaluator.budgets.getLast());
        assertEquals(40, report.elapsedNanos());
    }

    @Test
    void candidateRuntimeOverrunIsInconclusiveRatherThanAConfirmation() {
        evaluator.duration = 11;
        var report = reducer.reduce(plan(3), TARGET, evaluator, new ReductionOptions(100, Duration.ofSeconds(1), Duration.ofNanos(10), 1, 0));
        assertEquals(Termination.ORIGINAL_INCONCLUSIVE, report.termination());
        assertNull(report.reproducer());
    }

    @Test
    void timeSpentCheckingContextCannotStartAnEvaluationAfterTheDeadline() {
        evaluator.contextDelay = 10;
        var limits = new ReductionOptions(100, Duration.ofNanos(15), Duration.ofNanos(10), 1, 0);
        var report = reducer.reduce(plan(3), TARGET, evaluator, limits);
        assertEquals(Termination.RUNTIME_LIMIT, report.termination());
        assertTrue(evaluator.inputs.isEmpty());
        assertEquals(0, report.candidateEvaluations());
    }

    @Test
    void interruptedEvaluationRestoresFlagAndRetainsBest() {
        evaluator.behaviour = p -> { if (evaluator.inputs.size() > 2) throw new InterruptedException(); return YES; };
        try {
            var report = reducer.reduce(plan(8), TARGET, evaluator, options(100));
            assertEquals(Termination.INTERRUPTED, report.termination());
            assertEquals(8, report.reducedDeliveryCount());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test
    void cancellationAndPreexistingInterruptionDoNotStartCandidates() {
        var cancel = new AtomicBoolean(true);
        var cancelled = new SequenceReducer(clock, cancel::get).reduce(plan(3), TARGET, evaluator, options(100));
        assertEquals(Termination.CANCELLED, cancelled.termination());
        assertEquals(0, evaluator.inputs.size());
        Thread.currentThread().interrupt();
        try {
            var interrupted = reducer.reduce(plan(3), TARGET, evaluator, options(100));
            assertEquals(Termination.INTERRUPTED, interrupted.termination());
            assertEquals(0, evaluator.inputs.size());
        } finally { Thread.interrupted(); }
    }

    @Test
    void cancellationDuringEvaluationKeepsEarlierConfirmedPlanAndStopsFurtherCandidates() {
        var cancel = new AtomicBoolean();
        evaluator.behaviour = p -> { if (evaluator.inputs.size() == 3) cancel.set(true); return YES; };
        var report = new SequenceReducer(clock, cancel::get).reduce(plan(8), TARGET, evaluator, options(100));
        assertEquals(Termination.CANCELLED, report.termination());
        assertEquals(3, report.candidateEvaluations());
        assertEquals(8, report.reducedDeliveryCount());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void changingOriginalFailureReproductionIsReportedAsUnstable() {
        evaluator.behaviour = p -> evaluator.inputs.size() == 1 ? YES : NO;
        var report = reducer.reduce(plan(4), TARGET, evaluator, options(100));
        assertEquals(Termination.UNSTABLE, report.termination());
        assertEquals(4, report.reducedDeliveryCount());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void finalVerificationDetectsUnstableReproducerAndRetainsHistoricalEvidence() {
        evaluator.context = null;
        int[] originalRuns = {0};
        evaluator.behaviour = p -> {
            if (p.deliveries().size() == 1) return ++originalRuns[0] <= 2 ? YES : NO;
            return NO;
        };
        var report = reducer.reduce(plan(1), TARGET, evaluator, options(100));
        assertEquals(Termination.UNSTABLE, report.termination());
        assertEquals(Verification.UNSTABLE, report.finalVerification());
        assertEquals(REPRODUCED, report.finalEvidence().outcome());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void finalInconclusiveVerificationDoesNotClaimMinimality() {
        int[] fullRuns = {0};
        evaluator.behaviour = p -> p.deliveries().isEmpty() ? NO : ++fullRuns[0] <= 2 ? YES : CandidateResult.inconclusive("offline");
        var report = reducer.reduce(plan(1), TARGET, evaluator, options(100));
        assertEquals(Termination.FINAL_INCONCLUSIVE, report.termination());
        assertEquals(Verification.INCONCLUSIVE, report.finalVerification());
        assertEquals(Minimality.UNVERIFIED, report.minimality());
    }

    @Test
    void evaluatorExceptionsAreInconclusiveAndUnknownTargetsAreRejectedBeforeEvaluation() {
        evaluator.behaviour = p -> { throw new java.io.IOException("offline"); };
        assertEquals(Termination.ORIGINAL_INCONCLUSIVE, reducer.reduce(plan(3), TARGET, evaluator, options(100)).termination());
        int count = evaluator.inputs.size();
        var unknown = new FailureSignature("other.rule", TARGET.failureClassification(), TARGET.affectedEntities());
        assertThrows(IllegalArgumentException.class, () -> reducer.reduce(plan(3), unknown, evaluator, options(100)));
        assertEquals(count, evaluator.inputs.size());
    }

    @Test
    void signedMonotonicCounterCanWrapAndOptionalFinalVerificationCanBeDisabled() {
        clock.now = Long.MAX_VALUE - 5;
        evaluator.duration = 10;
        evaluator.behaviour = p -> p.deliveries().isEmpty() ? NO : YES;
        var report = reducer.reduce(plan(1), TARGET, evaluator,
                new ReductionOptions(100, Duration.ofSeconds(1), Duration.ofMillis(1), 1, 0));
        assertEquals(Verification.NOT_REQUESTED, report.finalVerification());
        assertEquals(Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
        assertEquals(20, report.elapsedNanos());
    }

    @Test
    void validatesBudgetsWithoutOverflow() {
        assertThrows(IllegalArgumentException.class, () -> new ReductionOptions(0, Duration.ofSeconds(1), Duration.ofSeconds(1), 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReductionOptions(1, Duration.ofSeconds(Long.MAX_VALUE), Duration.ofSeconds(1), 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReductionOptions(1, Duration.ofSeconds(1), Duration.ZERO, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReductionOptions(1, Duration.ofSeconds(1), Duration.ofSeconds(1), 0, 1));
    }

    private static ReductionOptions options(int max) {
        return new ReductionOptions(max, Duration.ofSeconds(100), Duration.ofSeconds(1), 2, 2);
    }

    private static Set<Integer> sources(ExecutionPlan plan) {
        return plan.deliveries().stream().map(DeliveryOccurrence::sourceEventIndex).collect(java.util.stream.Collectors.toSet());
    }

    static ExecutionPlan plan(int count) {
        var events = new ArrayList<Event>(); var deliveries = new ArrayList<DeliveryOccurrence>();
        for (int i = 0; i < count; i++) {
            events.add(new Event(new UUID(0, i), "fictional.event", Instant.EPOCH,
                    Map.of("entity", "e" + i, "nested", Map.of("items", List.of("fictional")))));
            deliveries.add(new DeliveryOccurrence(i, i, 0, i * 10L));
        }
        return new ExecutionPlan("reduction", 42, "saved-test-v1", new MutationConfig(false, 0, 10), events, deliveries, List.of(TARGET.invariantId()));
    }

    private static class Clock implements LongSupplier { long now; public long getAsLong() { return now; } }
    @FunctionalInterface private interface Behaviour { CandidateResult run(ExecutionPlan plan) throws Exception; }
    private final class Fake implements CandidateEvaluator {
        final List<ExecutionPlan> inputs = new ArrayList<>();
        final List<Duration> budgets = new ArrayList<>();
        Context context = new Context("empty state v1", "fictional execution v1");
        Behaviour behaviour = p -> YES;
        long duration;
        long contextDelay;
        @Override public Context cacheContext() { clock.now += contextDelay; return context; }
        public CandidateResult evaluate(ExecutionPlan plan, Duration budget) throws Exception {
            inputs.add(plan); budgets.add(budget);
            try { return behaviour.run(plan); } finally { clock.now += duration; }
        }
    }
}

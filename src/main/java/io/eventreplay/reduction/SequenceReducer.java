package io.eventreplay.reduction;

import io.eventreplay.generation.ExecutionPlan;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;

import static io.eventreplay.reduction.CandidateResult.Outcome;
import static io.eventreplay.reduction.ReductionReport.*;

/** Complement-based ddmin, followed by an explicit single-occurrence deletion audit. No mutation regeneration. */
public final class SequenceReducer {
    private final LongSupplier nanoTime;
    private final BooleanSupplier cancelled;

    public SequenceReducer() { this(System::nanoTime, () -> false); }
    public SequenceReducer(LongSupplier nanoTime, BooleanSupplier cancelled) {
        this.nanoTime = Objects.requireNonNull(nanoTime); this.cancelled = Objects.requireNonNull(cancelled);
    }

    public ReductionReport reduce(ExecutionPlan original, FailureSignature target, CandidateEvaluator evaluator, ReductionOptions options) {
        Objects.requireNonNull(original); Objects.requireNonNull(target); Objects.requireNonNull(evaluator); Objects.requireNonNull(options);
        if (!original.invariants().contains(target.invariantId())) throw new IllegalArgumentException("target invariant is not requested by the plan");
        return new Run(original, target, evaluator, options).reduce();
    }

    private record CacheKey(List<Integer> positions, Duration budget, CandidateEvaluator.Context context) { }
    private record Attempt(CandidateResult result, boolean cached) { }

    private final class Run {
        final ExecutionPlan original;
        final FailureSignature target;
        final CandidateEvaluator evaluator;
        final ReductionOptions options;
        final long start = nanoTime.getAsLong();
        final CandidateEvaluator.Context context;
        final LinkedHashMap<CacheKey, CandidateResult> cache = new LinkedHashMap<>();
        int cachePositions;
        int evaluations, confirmed, rejected, inconclusive, hits;
        List<Integer> best;
        CandidateResult originalEvidence, bestEvidence;
        List<RemovalCheck> removals = List.of();
        Termination stop;
        Verification verification = Verification.NOT_RUN;

        Run(ExecutionPlan original, FailureSignature target, CandidateEvaluator evaluator, ReductionOptions options) {
            this.original = original; this.target = target; this.evaluator = evaluator; this.options = options;
            context = evaluator.cacheContext();
        }

        ReductionReport reduce() {
            List<Integer> all = IntStream.range(0, original.deliveries().size()).boxed().toList();
            for (int i = 0; i < options.originalVerifications() && stop == null; i++) {
                Attempt attempt = evaluate(all, false);
                if (attempt == null) break;
                if (i == 0) originalEvidence = attempt.result();
                if (stop != null) break;
                if (attempt.result().outcome() != Outcome.REPRODUCED) {
                    stop = attempt.result().outcome() == Outcome.INCONCLUSIVE ? Termination.ORIGINAL_INCONCLUSIVE
                            : best == null ? Termination.ORIGINAL_NOT_REPRODUCED : Termination.UNSTABLE;
                    break;
                }
                accept(all, attempt.result());
            }
            int partitions = 2;
            while (stop == null && best != null && best.size() >= 2) {
                int size = best.size();
                boolean reduced = false;
                for (int chunk = 0; chunk < partitions && stop == null; chunk++) {
                    int from = chunk * size / partitions, to = (chunk + 1) * size / partitions;
                    var candidate = remove(best, from, to);
                    Attempt attempt = evaluate(candidate, true);
                    if (attempt != null && stop == null && attempt.result().outcome() == Outcome.REPRODUCED) {
                        accept(candidate, attempt.result());
                        partitions = Math.min(best.size(), Math.max(2, partitions - 1));
                        reduced = true;
                        break;
                    }
                }
                if (stop != null || best.size() < 2) break;
                if (!reduced) {
                    if (partitions == size) break;
                    partitions = Math.min(size, partitions * 2);
                }
            }
            boolean auditComplete = false;
            while (stop == null && best != null) {
                var checked = new ArrayList<RemovalCheck>();
                boolean reduced = false;
                for (int i = 0; i < best.size() && stop == null; i++) {
                    var candidate = remove(best, i, i + 1);
                    Attempt attempt = evaluate(candidate, true);
                    if (attempt == null || stop != null) break;
                    if (attempt.result().outcome() == Outcome.REPRODUCED) {
                        accept(candidate, attempt.result()); reduced = true; break;
                    }
                    checked.add(new RemovalCheck(best.get(i), attempt.result().outcome(), attempt.cached()));
                }
                removals = List.copyOf(checked);
                if (!reduced) { auditComplete = stop == null; break; }
            }
            if (stop == null && best != null) {
                verification = options.finalVerifications() == 0 ? Verification.NOT_REQUESTED : Verification.VERIFIED;
                for (int i = 0; i < options.finalVerifications() && stop == null; i++) {
                    Attempt attempt = evaluate(best, false);
                    if (attempt == null) { verification = Verification.INCONCLUSIVE; break; }
                    if (stop != null || attempt.result().outcome() == Outcome.INCONCLUSIVE) {
                        verification = Verification.INCONCLUSIVE;
                        if (stop == null) stop = Termination.FINAL_INCONCLUSIVE;
                    } else if (attempt.result().outcome() == Outcome.NOT_REPRODUCED) {
                        verification = Verification.UNSTABLE; stop = Termination.UNSTABLE;
                    } else bestEvidence = attempt.result();
                }
            }
            Minimality minimality = stop == null && auditComplete && removals.stream().allMatch(r -> r.outcome() == Outcome.NOT_REPRODUCED)
                    ? Minimality.ONE_MINIMAL_FIXED_TIMING : Minimality.UNVERIFIED;
            if (stop == null) stop = Termination.SEARCH_COMPLETE;
            ExecutionPlan reproducer = best == null ? null : plan(best);
            Integer count = best == null ? null : best.size();
            Double percentage = count == null ? null : all.isEmpty() ? 0 : 100.0 * (all.size() - count) / all.size();
            return new ReductionReport(original, target, reproducer, best == null ? List.of() : best, all.size(), count, percentage,
                    evaluations, confirmed, rejected, inconclusive, hits, elapsed(), stop, minimality, verification,
                    removals, originalEvidence, bestEvidence);
        }

        private void accept(List<Integer> positions, CandidateResult result) {
            best = List.copyOf(positions); bestEvidence = result; removals = List.of();
        }

        private ExecutionPlan plan(List<Integer> positions) {
            return positions.size() == original.deliveries().size() ? original : original.retaining(positions);
        }

        private Attempt evaluate(List<Integer> positions, boolean useCache) {
            if (!available()) return null;
            if (!Objects.equals(context, evaluator.cacheContext())) { stop = Termination.CONTEXT_CHANGED; return null; }
            long remaining = options.totalTimeout().toNanos() - elapsed();
            if (remaining <= 0) { stop = Termination.RUNTIME_LIMIT; return null; }
            Duration budget = Duration.ofNanos(Math.min(remaining, options.candidateTimeout().toNanos()));
            var key = new CacheKey(List.copyOf(positions), budget, context);
            if (useCache && context != null && cache.containsKey(key)) {
                if (!available()) return null;
                hits++; return new Attempt(cache.get(key), true);
            }
            if (evaluations >= options.maxEvaluations()) { stop = Termination.EVALUATION_LIMIT; return null; }
            long attemptStart = nanoTime.getAsLong();
            CandidateResult result;
            ExecutionPlan candidate = plan(positions);
            try {
                result = Objects.requireNonNull(evaluator.evaluate(candidate, budget), "candidate result is required");
                if (result.report() != null) {
                    if (!candidate.equals(result.report().execution().plan())) result = CandidateResult.inconclusive("evaluator reported a different plan");
                    else result = CandidateResult.from(result.report(), target);
                }
                if (result.outcome() == Outcome.REPRODUCED && !target.matches(result.evidence())) {
                    result = new CandidateResult(Outcome.NOT_REPRODUCED, result.evidence(), result.report(), "different failure signature");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt(); stop = Termination.INTERRUPTED;
                result = CandidateResult.inconclusive("candidate evaluation interrupted");
            } catch (Exception exception) {
                result = CandidateResult.inconclusive("candidate evaluation failed: " + exception.getClass().getSimpleName());
            }
            long duration = nanoTime.getAsLong() - attemptStart;
            if (duration < 0) throw new IllegalStateException("reduction clock moved backwards");
            if (duration > budget.toNanos()) result = CandidateResult.inconclusive("candidate exceeded its execution budget");
            if (!Objects.equals(context, evaluator.cacheContext())) { stop = Termination.CONTEXT_CHANGED; result = CandidateResult.inconclusive("candidate context changed"); }
            if (Thread.currentThread().isInterrupted()) stop = Termination.INTERRUPTED;
            else if (cancelled.getAsBoolean()) stop = Termination.CANCELLED;
            else if (elapsed() >= options.totalTimeout().toNanos()) stop = Termination.RUNTIME_LIMIT;
            if (stop != null) result = CandidateResult.inconclusive("candidate confirmation interrupted by " + stop);
            evaluations++;
            switch (result.outcome()) {
                case REPRODUCED -> confirmed++;
                case NOT_REPRODUCED -> rejected++;
                case INCONCLUSIVE -> inconclusive++;
            }
            if (context != null && stop == null && result.outcome() != Outcome.INCONCLUSIVE) {
                // Cache only bounded evidence, not every full HTTP report. Never cache inconclusive outcomes.
                CandidateResult previous = cache.put(key, new CandidateResult(result.outcome(), result.evidence(), null, result.detail()));
                if (previous == null) cachePositions += positions.size();
                while (cache.size() > 512 || cachePositions > 100_000) {
                    var oldest = cache.entrySet().iterator(); var entry = oldest.next();
                    cachePositions -= entry.getKey().positions().size(); oldest.remove();
                }
            }
            return new Attempt(result, false);
        }

        private boolean available() {
            if (stop != null) return false;
            if (Thread.currentThread().isInterrupted()) stop = Termination.INTERRUPTED;
            else if (cancelled.getAsBoolean()) stop = Termination.CANCELLED;
            else if (elapsed() >= options.totalTimeout().toNanos()) stop = Termination.RUNTIME_LIMIT;
            return stop == null;
        }

        private long elapsed() {
            long duration = nanoTime.getAsLong() - start;
            if (duration < 0) throw new IllegalStateException("reduction clock moved backwards");
            return duration;
        }
    }

    private static List<Integer> remove(List<Integer> positions, int from, int to) {
        var remaining = new ArrayList<Integer>(positions.size() - (to - from));
        remaining.addAll(positions.subList(0, from)); remaining.addAll(positions.subList(to, positions.size()));
        return List.copyOf(remaining);
    }
}

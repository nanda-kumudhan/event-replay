package io.eventreplay.execution;

import io.eventreplay.generation.DeliveryOccurrence;
import io.eventreplay.generation.ExecutionPlan;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;

import static io.eventreplay.execution.ExecutionReport.Status;

/** Sequential execution of existing occurrences; no generation, retry or invariant evaluation. */
public final class PlanExecutor {
    public static final int MAX_CAPTURED_RESPONSE_CHARS = 1_048_576;
    private final ExecutionTiming timing;

    public PlanExecutor() { this(ExecutionTiming.system()); }
    public PlanExecutor(ExecutionTiming timing) { this.timing = Objects.requireNonNull(timing, "timing is required"); }

    public ExecutionReport execute(ExecutionPlan plan, EventTransport transport, ExecutionOptions options) {
        Objects.requireNonNull(plan, "plan is required");
        Objects.requireNonNull(transport, "transport is required");
        Objects.requireNonNull(options, "options is required");
        long origin = timing.nanoTime();
        long budget = options.overallTimeout().toNanos();
        var results = new ArrayList<DeliveryResult>(plan.deliveries().size());
        Status status = plan.deliveries().size() > options.maxDeliveries() ? Status.LIMIT_REACHED : Status.COMPLETED;
        String detail = status == Status.LIMIT_REACHED ? "plan exceeds configured maxDeliveries; nothing was sent" : null;
        int capturedChars = 0;
        for (var occurrence : plan.deliveries()) {
            if (status != Status.COMPLETED) {
                results.add(skipped(occurrence, detail));
                continue;
            }
            Long started = null;
            try {
                long planned = Math.multiplyExact(occurrence.offsetMillis(), 1_000_000L);
                if (!waitUntil(planned, origin, budget)) {
                    status = Status.TIMED_OUT;
                    detail = "overall execution timeout reached while waiting";
                    results.add(skipped(occurrence, detail));
                    continue;
                }
                long now = elapsed(origin);
                long remaining = budget - now;
                if (remaining <= 0) {
                    status = Status.TIMED_OUT;
                    detail = "overall execution timeout reached before transmission";
                    results.add(skipped(occurrence, detail));
                    continue;
                }
                started = now;
                var attemptBudget = Duration.ofNanos(Math.min(options.requestTimeout().toNanos(), remaining));
                TransportResult attempt;
                try {
                    attempt = transport.send(plan.sourceEvents().get(occurrence.sourceEventIndex()), attemptBudget);
                } catch (RuntimeException exception) {
                    attempt = new TransportResult(DeliveryOutcome.TRANSPORT_FAILURE, null, "",
                            HttpEventTransport.concise(exception.getClass().getSimpleName() + ": " + exception.getMessage()));
                }
                long finished = elapsed(origin);
                results.add(new DeliveryResult(occurrence, attempt.outcome(), attempt.httpStatus(), started, finished,
                        attempt.responseBody(), attempt.error()));
                capturedChars = Math.addExact(capturedChars, attempt.responseBody().length());
                if (attempt.outcome() == DeliveryOutcome.TRANSPORT_FAILURE || attempt.outcome() == DeliveryOutcome.TIMED_OUT) {
                    status = attempt.outcome() == DeliveryOutcome.TIMED_OUT ? Status.TIMED_OUT : Status.TRANSPORT_FAILED;
                    detail = attempt.error();
                } else if (Thread.currentThread().isInterrupted()) {
                    status = Status.INTERRUPTED;
                    detail = "interrupted after receiving a response";
                } else if (finished >= budget) {
                    status = Status.TIMED_OUT;
                    detail = "overall execution timeout reached after receiving a response";
                } else if (capturedChars >= MAX_CAPTURED_RESPONSE_CHARS && results.size() < plan.deliveries().size()) {
                    status = Status.LIMIT_REACHED;
                    detail = "aggregate response capture limit reached";
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                status = Status.INTERRUPTED;
                detail = started == null ? "interrupted while waiting; occurrence not attempted"
                        : "interrupted during attempt; application effect may be unknown";
                results.add(started == null ? skipped(occurrence, detail)
                        : new DeliveryResult(occurrence, DeliveryOutcome.INTERRUPTED, null, started, elapsed(origin), "", detail));
            }
        }
        return new ExecutionReport(plan, transport.endpoint(), options, status, elapsed(origin), results, detail);
    }

    private boolean waitUntil(long planned, long origin, long budget) throws InterruptedException {
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("execution interrupted");
            long elapsed = elapsed(origin);
            if (elapsed >= budget) return false;
            if (elapsed >= planned) return true;
            timing.sleepNanos(Math.min(planned - elapsed, budget - elapsed));
        }
    }

    private long elapsed(long origin) {
        // Subtraction intentionally supports System.nanoTime's signed counter wrapping.
        long elapsed = timing.nanoTime() - origin;
        if (elapsed < 0) throw new IllegalStateException("execution clock moved backwards");
        return elapsed;
    }

    private static DeliveryResult skipped(DeliveryOccurrence occurrence, String detail) {
        return new DeliveryResult(occurrence, DeliveryOutcome.NOT_ATTEMPTED, null, null, null, "", detail);
    }
}

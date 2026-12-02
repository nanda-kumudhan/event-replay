package io.eventreplay.example;

import io.eventreplay.execution.DeliveryOutcome;
import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.invariant.InvariantExecutionReport;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.reduction.ReductionReport;

import java.io.PrintStream;
import java.util.Locale;

/** Human summaries belong on stderr; saved JSON remains the complete report. */
public final class ConsoleSummary {
    private ConsoleSummary() { }

    public static void plan(ExecutionPlan plan, PrintStream output) {
        output.println("PLAN     " + line(plan.scenarioName()));
        output.printf(Locale.ROOT, "         seed=%d  events=%d  deliveries=%d  checks=%d%n",
                plan.seed(), plan.sourceEvents().size(), plan.deliveries().size(), plan.invariants().size());
    }

    public static void execution(ExecutionReport report, PrintStream output) {
        long attempted = report.deliveries().stream().filter(d -> d.outcome() != DeliveryOutcome.NOT_ATTEMPTED).count();
        long succeeded = report.deliveries().stream().filter(d -> d.outcome() == DeliveryOutcome.SUCCESS).count();
        long rejected = report.deliveries().stream().filter(d -> d.outcome() == DeliveryOutcome.HTTP_REJECTED).count();
        output.printf(Locale.ROOT, "REPLAY   %s  attempted=%d/%d  succeeded=%d  HTTP-rejected=%d  %.1f ms%n",
                report.status(), attempted, report.deliveries().size(), succeeded, rejected, report.elapsedNanos() / 1_000_000.0);
        if (report.terminationDetail() != null) output.println("         " + line(report.terminationDetail()));
        // A completed delivery plan is not proof that business invariants passed.
        var unsuccessful = report.deliveries().stream().filter(d -> d.outcome() != DeliveryOutcome.SUCCESS).toList();
        unsuccessful.stream().limit(8).forEach(d ->
                output.printf("         delivery %d: %s%s%n", d.delivery().position(), d.outcome(),
                        d.httpStatus() == null ? "" : " (HTTP " + d.httpStatus() + ")"));
        if (unsuccessful.size() > 8) output.println("         " + (unsuccessful.size() - 8) + " more outcomes; see JSON");
    }

    public static void invariants(InvariantExecutionReport report, PrintStream output) {
        execution(report.execution(), output);
        output.println("CHECKS   " + report.status());
        report.invariants().forEach(result -> {
            output.println("         " + result.status() + "  " + result.invariantId());
            output.println("           " + line(result.explanation()));
            if (result.status() != InvariantStatus.PASS) {
                output.println("           expected: " + line(result.expectedBehaviour()));
                output.println("           rule: " + result.failureClassification());
                if (!result.evidence().isEmpty()) output.println("           evidence: " + line(result.evidence().toString()));
            }
        });
    }

    public static void reduction(ReductionReport report, PrintStream output) {
        output.println("REDUCE   " + report.termination());
        output.println("         target: " + report.target().invariantId() + " / " + report.target().failureClassification());
        output.println("         identity: " + line(report.target().affectedEntities().toString()));
        if (report.reproducer() == null) {
            output.println("         No confirmed reproducer. A missing or inconclusive target is not a passing application.");
        } else {
            output.printf(Locale.ROOT, "         deliveries: %d -> %d (%.1f%% removed)%n",
                    report.originalDeliveryCount(), report.reducedDeliveryCount(), report.reductionPercentage());
            output.println("         retained positions: " + report.retainedPositions());
        }
        output.printf(Locale.ROOT, "         evaluated=%d  inconclusive=%d  cache-hits=%d  %.1f ms%n",
                report.candidateEvaluations(), report.inconclusiveCandidates(), report.cacheHits(), report.elapsedNanos() / 1_000_000.0);
        output.println("         final replay: " + report.finalVerification());
        output.println("         minimality: " + (report.minimality() == ReductionReport.Minimality.ONE_MINIMAL_FIXED_TIMING
                ? "1-minimal at fixed timing; not proven globally shortest" : "unverified"));
    }

    private static String line(String value) {
        String clean = value.replaceAll("\\p{Cntrl}", " ");
        return clean.length() > 240 ? clean.substring(0, 240) + "... (see JSON)" : clean;
    }
}

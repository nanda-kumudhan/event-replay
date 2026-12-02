package io.eventreplay.example.orders;

import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.example.ConsoleSummary;
import io.eventreplay.generation.DeliveryOccurrence;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.reduction.CandidateResult;
import io.eventreplay.reduction.FailureSignature;
import io.eventreplay.reduction.ReductionOptions;
import io.eventreplay.reduction.ReductionReport;
import io.eventreplay.reduction.SequenceReducer;
import io.eventreplay.scenario.MutationConfig;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

/** Executable test-only demonstration against deliberate duplicate-capture faults, never the normal application. */
public final class FailureReductionExample {
    private FailureReductionExample() { }
    public static final FailureSignature TARGET = new FailureSignature("payments.no-double-capture",
            "payments.captured-exceeds-authorised.v1", Map.of("paymentId", "payment-demo-001"));

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: FailureReductionExample <output-directory>");
        Path output = Path.of(args[0]); Files.createDirectories(output);
        var mapper = JsonSupport.newMapper().writerWithDefaultPrettyPrinter();
        var original = originalPlan();
        var evaluator = new FaultyCandidateEvaluator(TARGET);
        var report = new SequenceReducer().reduce(original, TARGET, evaluator, ReductionOptions.defaults());
        if (report.reproducer() == null || report.minimality() != ReductionReport.Minimality.ONE_MINIMAL_FIXED_TIMING) {
            throw new IllegalStateException("fixture reduction did not establish a 1-minimal reproducer: " + report.termination());
        }
        mapper.writeValue(output.resolve("original-plan.json").toFile(), original);
        mapper.writeValue(output.resolve("reduced-plan.json").toFile(), report.reproducer());
        var savedPlan = JsonSupport.newMapper().readValue(Files.readAllBytes(output.resolve("reduced-plan.json")), ExecutionPlan.class);
        if (!savedPlan.equals(report.reproducer())) throw new IllegalStateException("saved reproducer changed during JSON round trip");
        CandidateResult replay = evaluator.evaluate(savedPlan, Duration.ofSeconds(10));
        if (replay.outcome() != CandidateResult.Outcome.REPRODUCED) throw new IllegalStateException("independent replay did not reproduce target");
        var independentChecks = new ArrayList<CandidateResult>();
        for (int i = 0; i < savedPlan.deliveries().size(); i++) {
            final int removed = i;
            var positions = IntStream.range(0, savedPlan.deliveries().size()).filter(p -> p != removed).boxed().toList();
            var checked = evaluator.evaluate(savedPlan.retaining(positions), Duration.ofSeconds(10));
            if (checked.outcome() != CandidateResult.Outcome.NOT_REPRODUCED) throw new IllegalStateException("independent single-removal audit failed");
            independentChecks.add(checked);
        }
        mapper.writeValue(output.resolve("reduction-report.json").toFile(), report);
        mapper.writeValue(output.resolve("independent-replay.json").toFile(), replay);
        mapper.writeValue(output.resolve("independent-removals.json").toFile(), independentChecks);
        System.out.println(mapper.writeValueAsString(report));
        System.err.println("FIXTURE  deliberately faulty duplicate capture; not the normal application");
        ConsoleSummary.reduction(report, System.err);
        System.err.println("AUDIT    independent replay: " + replay.outcome() + "; " + independentChecks.size()
                + "/" + savedPlan.deliveries().size() + " single removals rejected; " + evaluator.freshFixtures() + " fresh fixtures");
        System.err.println("FILES    " + output.toAbsolutePath());
    }

    public static ExecutionPlan originalPlan() {
        var target = OrderEventsExample.events();
        Event capture = new Event(UUID.fromString("00000000-0000-4000-8000-000000000003"), "payment.captured",
                Instant.parse("2026-01-01T12:00:02Z"), target.getLast().payload());
        var events = List.of(noise(101, "order.created", "a", "3.20"), target.getFirst(),
                noise(102, "payment.authorised", "a", "3.20"), target.getLast(),
                noise(201, "order.created", "b", "4.10"), noise(202, "payment.authorised", "b", "4.10"),
                capture, noise(103, "payment.captured", "a", "3.20"), noise(203, "payment.captured", "b", "4.10"));
        var deliveries = new ArrayList<DeliveryOccurrence>();
        for (int i = 0; i < events.size(); i++) deliveries.add(new DeliveryOccurrence(i, i, 0, i * 5L));
        deliveries.add(new DeliveryOccurrence(9, 6, 1, 45));
        return new ExecutionPlan("fictional duplicate capture with unrelated payments", 42, "controlled-fixture-plan-v1",
                new MutationConfig(false, 1, 5), events, deliveries, List.of("orders.payment-consistent", "payments.no-double-capture"));
    }

    private static Event noise(long id, String type, String suffix, String amount) {
        Map<String, Object> payload = type.equals("order.created") ? Map.of("orderId", "order-extra-" + suffix)
                : Map.of("orderId", "order-extra-" + suffix, "paymentId", "payment-extra-" + suffix,
                "amount", new BigDecimal(amount), "currency", "GBP");
        return new Event(new UUID(0, id), type, Instant.parse("2026-01-01T12:00:00Z"), payload);
    }
}

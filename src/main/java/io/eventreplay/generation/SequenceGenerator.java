package io.eventreplay.generation;

import io.eventreplay.scenario.Scenario;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/** Stateless generator using java.util.Random's specified 48-bit LCG and explicit mutation order. */
public final class SequenceGenerator {
    public static final String VERSION = "java-random-v1";

    public ExecutionPlan generate(Scenario scenario) {
        Objects.requireNonNull(scenario, "scenario is required");
        var config = scenario.mutations();
        int originals = scenario.events().size();
        int count = ExecutionPlan.checkedDeliveryCount(originals, config.duplicateCount());
        long worstOffset = Math.multiplyExact((long) count - 1, config.maxDelayMillis());
        if (worstOffset > ExecutionPlan.MAX_DURATION_MILLIS) {
            throw new IllegalArgumentException("worst-case cumulative delay exceeds "
                    + ExecutionPlan.MAX_DURATION_MILLIS + " milliseconds; reduce events, duplicates or maxDelayMillis");
        }

        Random random = new Random(scenario.seed());
        List<SourceOccurrence> sequence = new ArrayList<>(count);
        for (int i = 0; i < originals; i++) sequence.add(new SourceOccurrence(i, 0));
        int[] copies = new int[originals];
        for (int i = 0; i < config.duplicateCount(); i++) {
            // Draw only from the fixed original sequence, uniformly with replacement.
            int source = random.nextInt(originals);
            sequence.add(new SourceOccurrence(source, ++copies[source]));
        }
        if (config.shuffle()) {
            for (int i = sequence.size() - 1; i > 0; i--) {
                Collections.swap(sequence, i, random.nextInt(i + 1));
            }
        }
        List<DeliveryOccurrence> deliveries = new ArrayList<>(count);
        long offset = 0;
        for (int i = 0; i < count; i++) {
            if (i > 0 && config.maxDelayMillis() > 0) {
                offset = Math.addExact(offset, random.nextInt(config.maxDelayMillis() + 1));
            }
            var occurrence = sequence.get(i);
            deliveries.add(new DeliveryOccurrence(i, occurrence.source(), occurrence.number(), offset));
        }
        return new ExecutionPlan(scenario.name(), scenario.seed(), VERSION, config,
                scenario.events(), deliveries, scenario.invariants());
    }

    private record SourceOccurrence(int source, int number) { }
}

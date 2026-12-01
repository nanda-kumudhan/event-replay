package io.eventreplay.generation;

import io.eventreplay.core.Event;
import io.eventreplay.scenario.MutationConfig;

import java.util.BitSet;
import java.util.List;
import java.util.Objects;

/** Self-contained immutable data: consuming a plan does not require regenerating its mutations. */
public record ExecutionPlan(String scenarioName, long seed, String generatorVersion, MutationConfig mutations,
                            List<Event> sourceEvents, List<DeliveryOccurrence> deliveries, List<String> invariants) {
    public static final int MAX_DELIVERIES = 10_000;
    public static final long MAX_DURATION_MILLIS = 24L * 60 * 60 * 1000;

    public ExecutionPlan {
        Objects.requireNonNull(scenarioName, "scenarioName is required");
        if (scenarioName.isBlank() || scenarioName.length() > 128) {
            throw new IllegalArgumentException("scenarioName must be non-blank and at most 128 characters");
        }
        Objects.requireNonNull(generatorVersion, "generatorVersion is required");
        if (generatorVersion.isBlank() || generatorVersion.length() > 64) {
            throw new IllegalArgumentException("generatorVersion must be non-blank and at most 64 characters");
        }
        Objects.requireNonNull(mutations, "mutations is required");
        Objects.requireNonNull(sourceEvents, "sourceEvents is required");
        Objects.requireNonNull(deliveries, "deliveries is required");
        int count = checkedDeliveryCount(sourceEvents.size(), mutations.duplicateCount());
        if (deliveries.size() != count) {
            throw new IllegalArgumentException("deliveries must contain every original plus exactly duplicateCount extras");
        }
        sourceEvents = List.copyOf(sourceEvents);
        deliveries = List.copyOf(deliveries);
        invariants = List.copyOf(Objects.requireNonNull(invariants, "invariants is required"));
        if (invariants.isEmpty() || invariants.stream().anyMatch(ref -> !ref.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}"))) {
            throw new IllegalArgumentException("invariants must contain non-empty reference names, not expressions");
        }

        BitSet[] seen = new BitSet[sourceEvents.size()];
        long previousOffset = 0;
        int nextOriginal = 0;
        for (int i = 0; i < deliveries.size(); i++) {
            DeliveryOccurrence delivery = deliveries.get(i);
            if (delivery.position() != i || delivery.sourceEventIndex() >= sourceEvents.size()
                    || delivery.occurrence() > mutations.duplicateCount()) {
                throw new IllegalArgumentException("delivery position, source reference or occurrence is invalid at " + i);
            }
            if (i == 0 && delivery.offsetMillis() != 0 || delivery.offsetMillis() < previousOffset
                    || delivery.offsetMillis() - previousOffset > mutations.maxDelayMillis()) {
                throw new IllegalArgumentException("delivery offsets must start at zero and increase by at most maxDelayMillis");
            }
            previousOffset = delivery.offsetMillis();
            if (!mutations.shuffle() && delivery.occurrence() == 0 && delivery.sourceEventIndex() != nextOriginal++) {
                throw new IllegalArgumentException("original event order must be preserved when shuffle is disabled");
            }
            int source = delivery.sourceEventIndex();
            if (seen[source] == null) seen[source] = new BitSet();
            if (seen[source].get(delivery.occurrence())) {
                throw new IllegalArgumentException("each (sourceEventIndex, occurrence) must identify a unique delivery");
            }
            seen[source].set(delivery.occurrence());
        }
        for (BitSet occurrences : seen) {
            if (occurrences == null || !occurrences.get(0) || occurrences.length() != occurrences.cardinality()) {
                throw new IllegalArgumentException("every source needs its original and consecutively numbered copies");
            }
        }
    }

    static int checkedDeliveryCount(int originalCount, int duplicateCount) {
        if (originalCount < 1 || duplicateCount < 0) {
            throw new IllegalArgumentException("at least one original event and a non-negative duplicate count are required");
        }
        int count;
        try {
            count = Math.addExact(originalCount, duplicateCount);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("delivery count overflows the integer range", exception);
        }
        if (count > MAX_DELIVERIES) {
            throw new IllegalArgumentException("execution plan exceeds " + MAX_DELIVERIES + " deliveries");
        }
        return count;
    }
}

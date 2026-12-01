package io.eventreplay.invariant;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Classifications describe stable rules, never variable amounts, timings or exception messages. */
public record InvariantResult(String invariantId, InvariantStatus status, String explanation,
                              String expectedBehaviour, Map<String, String> evidence, String failureClassification) {
    public InvariantResult {
        requireIdentifier(invariantId);
        Objects.requireNonNull(status, "status is required");
        if (explanation == null || explanation.isBlank() || expectedBehaviour == null || expectedBehaviour.isBlank()) {
            throw new IllegalArgumentException("explanation and expectedBehaviour are required");
        }
        var copy = new TreeMap<String, String>();
        evidence.forEach((key, value) -> copy.put(Objects.requireNonNull(key), Objects.requireNonNull(value)));
        evidence = Collections.unmodifiableMap(copy);
        if (status == InvariantStatus.PASS) {
            if (failureClassification != null) throw new IllegalArgumentException("passes have no failure classification");
        } else requireIdentifier(failureClassification);
    }

    static void requireIdentifier(String id) {
        if (id == null || !id.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("a stable identifier of 1 to 128 characters is required");
        }
    }
}

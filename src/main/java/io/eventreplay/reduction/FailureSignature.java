package io.eventreplay.reduction;

import io.eventreplay.invariant.InvariantResult;
import io.eventreplay.invariant.InvariantStatus;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Explicitly selected entity evidence is part of identity; mutable descriptions and timings are excluded. */
public record FailureSignature(String invariantId, String failureClassification, Map<String, String> affectedEntities) {
    public FailureSignature {
        if (invariantId == null || !invariantId.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}")
                || failureClassification == null || !failureClassification.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("invariantId and failureClassification must be stable identifiers");
        }
        var copy = new TreeMap<String, String>();
        affectedEntities.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || value.isBlank()) throw new IllegalArgumentException("entity keys and values must be non-blank");
            copy.put(key, value);
        });
        affectedEntities = Collections.unmodifiableMap(copy);
    }

    public static FailureSignature from(InvariantResult result, List<String> entityEvidenceKeys) {
        if (result.status() != InvariantStatus.VIOLATION) throw new IllegalArgumentException("select a confirmed business violation");
        var entities = new TreeMap<String, String>();
        for (String key : entityEvidenceKeys) {
            String value = result.evidence().get(key);
            if (value == null) throw new IllegalArgumentException("missing entity evidence: " + key);
            entities.put(key, value);
        }
        return new FailureSignature(result.invariantId(), result.failureClassification(), entities);
    }

    public boolean matches(InvariantResult result) {
        return result != null && result.status() == InvariantStatus.VIOLATION && invariantId.equals(result.invariantId())
                && failureClassification.equals(result.failureClassification())
                && affectedEntities.entrySet().stream().allMatch(e -> e.getValue().equals(result.evidence().get(e.getKey())));
    }
}

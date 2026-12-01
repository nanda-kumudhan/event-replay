package io.eventreplay.invariant;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Explicit registration only: scenario identifiers are data, never class names or expressions. */
public final class InvariantRegistry<S> {
    private final Map<String, Invariant<S>> invariants;

    public InvariantRegistry(Collection<? extends Invariant<S>> checks) {
        var registered = new LinkedHashMap<String, Invariant<S>>();
        for (var check : checks) {
            Objects.requireNonNull(check, "invariant is required");
            InvariantResult.requireIdentifier(check.id());
            if (registered.putIfAbsent(check.id(), check) != null) {
                throw new IllegalArgumentException("duplicate invariant identifier: " + check.id());
            }
        }
        invariants = Map.copyOf(registered);
    }

    public List<Invariant<S>> resolve(List<String> references) {
        // Resolve the complete list before returning, so a later typo cannot allow earlier deliveries.
        return references.stream().map(id -> {
            var check = invariants.get(id);
            if (check == null) throw new IllegalArgumentException("unknown invariant identifier: " + id);
            return check;
        }).toList();
    }
}

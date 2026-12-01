package io.eventreplay.scenario;

import io.eventreplay.core.Event;

import java.util.List;
import java.util.Objects;

/** An ordered event sequence and configuration, with no execution behaviour. */
public record Scenario(String name, long seed, List<Event> events,
                       MutationConfig mutations, List<String> invariants) {
    public Scenario {
        Objects.requireNonNull(name, "name is required");
        if (name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("name must contain 1 to 128 characters and must not be blank");
        }
        Objects.requireNonNull(events, "events is required");
        if (events.isEmpty()) {
            throw new IllegalArgumentException("events must contain at least one event");
        }
        for (int i = 0; i < events.size(); i++) {
            Objects.requireNonNull(events.get(i), "events[" + i + "] must not be null");
        }
        events = List.copyOf(events);
        Objects.requireNonNull(mutations, "mutations is required");
        Objects.requireNonNull(invariants, "invariants is required");
        if (invariants.isEmpty()) {
            throw new IllegalArgumentException("invariants must contain at least one reference");
        }
        for (int i = 0; i < invariants.size(); i++) {
            String reference = Objects.requireNonNull(invariants.get(i), "invariants[" + i + "] must not be null");
            if (!reference.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}")) {
                throw new IllegalArgumentException("invariants[" + i
                        + "] must be a reference starting with a letter, followed by letters, digits, '.', '_' or '-'"
                        + " (maximum 128 characters)");
            }
        }
        invariants = List.copyOf(invariants);
    }
}

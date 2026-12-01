package io.eventreplay.scenario;

import io.eventreplay.core.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScenarioTest {
    private static final Event EVENT = new Event(
            UUID.fromString("00000000-0000-4000-8000-000000000001"),
            "order.created", Instant.EPOCH, Map.of("orderId", "order-demo-001"));
    private static final MutationConfig MUTATIONS = new MutationConfig(false, 0, 0);

    @Test
    void snapshotsListsWhileAllowingIntentionalDuplicateEvents() {
        List<Event> events = new ArrayList<>(List.of(EVENT, EVENT));
        List<String> invariants = new ArrayList<>(List.of("orders.payment-consistent"));
        Scenario scenario = new Scenario("duplicate delivery", -42, events, MUTATIONS, invariants);
        Scenario original = new Scenario("duplicate delivery", -42, List.of(EVENT, EVENT),
                MUTATIONS, List.of("orders.payment-consistent"));
        int hash = scenario.hashCode();

        events.clear();
        invariants.clear();

        assertEquals(original, scenario);
        assertEquals(hash, scenario.hashCode());
        assertEquals(2, scenario.events().size());
        assertThrows(UnsupportedOperationException.class, () -> scenario.events().clear());
        assertThrows(UnsupportedOperationException.class, () -> scenario.invariants().clear());
    }

    @Test
    void validatesRequiredScenarioFields() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> scenario(null, List.of(EVENT), MUTATIONS, List.of("orders.valid"))),
                () -> assertThrows(NullPointerException.class,
                        () -> scenario("test", null, MUTATIONS, List.of("orders.valid"))),
                () -> assertThrows(NullPointerException.class,
                        () -> scenario("test", List.of(EVENT), null, List.of("orders.valid"))),
                () -> assertThrows(NullPointerException.class,
                        () -> scenario("test", List.of(EVENT), MUTATIONS, null)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> scenario("test", List.of(), MUTATIONS, List.of("orders.valid"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> scenario("test", List.of(EVENT), MUTATIONS, List.of())),
                () -> assertThrows(NullPointerException.class,
                        () -> scenario("test", Arrays.asList(EVENT, null), MUTATIONS, List.of("orders.valid"))),
                () -> assertThrows(NullPointerException.class,
                        () -> scenario("test", List.of(EVENT), MUTATIONS, Arrays.asList("orders.valid", null))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void rejectsBlankNames(String name) {
        assertThrows(IllegalArgumentException.class,
                () -> scenario(name, List.of(EVENT), MUTATIONS, List.of("orders.valid")));
    }

    @Test
    void limitsNameLength() {
        scenario("a".repeat(128), List.of(EVENT), MUTATIONS, List.of("orders.valid"));
        assertThrows(IllegalArgumentException.class,
                () -> scenario("a".repeat(129), List.of(EVENT), MUTATIONS, List.of("orders.valid")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "order is paid", "${run()}", "orders[0]", "1invalid"})
    void acceptsInvariantReferencesRatherThanExecutableExpressions(String reference) {
        assertThrows(IllegalArgumentException.class,
                () -> scenario("test", List.of(EVENT), MUTATIONS, List.of(reference)));
    }

    @Test
    void validatesMutationBoundaries() {
        assertEquals(new MutationConfig(true, 100, 60_000), new MutationConfig(true, 100, 60_000));
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, -1, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, 101, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, 0, -1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, 0, 60_001)));
    }

    private static Scenario scenario(String name, List<Event> events, MutationConfig mutations,
                                     List<String> invariants) {
        return new Scenario(name, 0, events, mutations, invariants);
    }
}

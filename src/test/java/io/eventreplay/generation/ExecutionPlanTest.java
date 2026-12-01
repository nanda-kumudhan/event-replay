package io.eventreplay.generation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.eventreplay.core.Event;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.scenario.MutationConfig;
import io.eventreplay.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionPlanTest {
    private static final List<Event> EVENTS = OrderEventsExample.events();
    private static final MutationConfig NONE = new MutationConfig(false, 0, 0);
    private static final List<DeliveryOccurrence> ORIGINALS = List.of(
            new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 0));

    @Test
    void snapshotsAllInputLists() {
        var events = new ArrayList<>(EVENTS);
        var deliveries = new ArrayList<>(ORIGINALS);
        var invariants = new ArrayList<>(List.of("orders.valid"));
        var plan = new ExecutionPlan("snapshot", 42, "test-v1", NONE, events, deliveries, invariants);
        events.clear();
        deliveries.clear();
        invariants.clear();
        assertEquals(EVENTS, plan.sourceEvents());
        assertEquals(ORIGINALS, plan.deliveries());
        assertEquals(List.of("orders.valid"), plan.invariants());
    }

    @Test
    void fullEventDataAndOccurrenceReferencesCanRoundTripWithoutRegeneratingMutations() throws Exception {
        var scenario = new Scenario("round trip", 42, EVENTS, new MutationConfig(true, 2, 10), List.of("orders.valid"));
        var plan = new SequenceGenerator().generate(scenario);
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        assertEquals(plan, mapper.readValue(mapper.writeValueAsString(plan), ExecutionPlan.class));
    }

    @Test
    void rejectsLostOriginalsDuplicateOccurrenceIdsAndInvalidReferences() {
        var copies = new MutationConfig(true, 1, 0);
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> plan(NONE, List.of(ORIGINALS.getFirst()))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(NONE, List.of(
                        ORIGINALS.getFirst(), new DeliveryOccurrence(1, 0, 0, 0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(NONE, List.of(
                        ORIGINALS.getFirst(), new DeliveryOccurrence(1, 2, 0, 0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(copies, List.of(
                        ORIGINALS.getFirst(), ORIGINALS.getLast(), new DeliveryOccurrence(2, 1, 0, 0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(copies, List.of(
                        ORIGINALS.getFirst(), ORIGINALS.getLast(), new DeliveryOccurrence(2, 1, 2, 0)))));
    }

    @Test
    void rejectsInvalidPositionsOriginalOrderAndOffsets() {
        var timed = new MutationConfig(true, 1, 10);
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> plan(NONE, List.of(
                        ORIGINALS.getFirst(), new DeliveryOccurrence(7, 1, 0, 0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(NONE, List.of(
                        new DeliveryOccurrence(0, 1, 0, 0), new DeliveryOccurrence(1, 0, 0, 0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(new MutationConfig(false, 0, 10), List.of(
                        new DeliveryOccurrence(0, 0, 0, 1), new DeliveryOccurrence(1, 1, 0, 2)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(timed, List.of(
                        ORIGINALS.getFirst(), new DeliveryOccurrence(1, 1, 0, 10), new DeliveryOccurrence(2, 1, 1, 9)))),
                () -> assertThrows(IllegalArgumentException.class, () -> plan(timed, List.of(
                        ORIGINALS.getFirst(), new DeliveryOccurrence(1, 1, 0, 11), new DeliveryOccurrence(2, 1, 1, 12)))));
    }

    @Test
    void guardsIntegerAdditionAndExtremeLongOffsetsWithoutAllocatingHugeLists() {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> ExecutionPlan.checkedDeliveryCount(Integer.MAX_VALUE, 100));
        assertInstanceOf(ArithmeticException.class, exception.getCause());
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new DeliveryOccurrence(0, 0, 0, Long.MAX_VALUE)),
                () -> assertThrows(IllegalArgumentException.class, () -> new DeliveryOccurrence(0, 0, 0, Long.MIN_VALUE)),
                () -> assertThrows(IllegalArgumentException.class, () -> new DeliveryOccurrence(-1, 0, 0, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new DeliveryOccurrence(0, -1, 0, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new DeliveryOccurrence(0, 0, -1, 0)));
    }

    @Test
    void enforcesTheActualDurationBoundaryIncludingWhenConstructingAPlanDirectly() {
        var events = Collections.nCopies(1441, EVENTS.getFirst());
        var deliveries = new ArrayList<DeliveryOccurrence>();
        for (int i = 0; i < events.size(); i++) deliveries.add(new DeliveryOccurrence(i, i, 0, i * 60_000L));
        var plan = new ExecutionPlan("one day", 42, "test-v1", new MutationConfig(false, 0, 60_000),
                events, deliveries, List.of("orders.valid"));
        assertEquals(ExecutionPlan.MAX_DURATION_MILLIS, plan.deliveries().getLast().offsetMillis());
        assertThrows(IllegalArgumentException.class,
                () -> new DeliveryOccurrence(1441, 1441, 0, ExecutionPlan.MAX_DURATION_MILLIS + 1));
    }

    @Test
    void rejectsMissingMetadataAndEmptyPlans() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> new ExecutionPlan(null, 42, "v1", NONE, EVENTS, ORIGINALS, List.of("orders.valid"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new ExecutionPlan("test", 42, " ", NONE, EVENTS, ORIGINALS, List.of("orders.valid"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new ExecutionPlan("test", 42, "v1", NONE, List.of(), List.of(), List.of("orders.valid"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new ExecutionPlan("test", 42, "v1", NONE, EVENTS, ORIGINALS, List.of())),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new ExecutionPlan("test", 42, "v1", NONE, EVENTS, ORIGINALS, List.of("${expression}"))));
    }

    private static ExecutionPlan plan(MutationConfig mutations, List<DeliveryOccurrence> deliveries) {
        return new ExecutionPlan("validation", 42, "test-v1", mutations, EVENTS, deliveries, List.of("orders.valid"));
    }
}

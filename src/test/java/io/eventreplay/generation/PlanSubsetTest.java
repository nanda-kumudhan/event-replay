package io.eventreplay.generation;

import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.scenario.MutationConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlanSubsetTest {
    private final ExecutionPlan original = new ExecutionPlan("subset", 42, "saved-v1", new MutationConfig(false, 2, 10),
            OrderEventsExample.events(), List.of(new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 10),
            new DeliveryOccurrence(2, 1, 1, 20), new DeliveryOccurrence(3, 1, 2, 30)), List.of("orders.valid"));

    @Test
    void preservesOffsetsSourcesAndOccurrenceIdentitiesAcrossGapsWithoutOriginalDeliveries() throws Exception {
        var subset = original.retaining(List.of(1, 3));
        assertEquals(List.of(new DeliveryOccurrence(0, 1, 0, 10), new DeliveryOccurrence(1, 1, 2, 30)), subset.deliveries());
        assertEquals(original.sourceEvents(), subset.sourceEvents());
        assertSame(original, subset.originalPlan());
        assertEquals(4, original.deliveries().size());
        var copyOnly = subset.retaining(List.of(1));
        assertEquals(2, copyOnly.deliveries().getFirst().occurrence());
        assertSame(original, copyOnly.originalPlan());
        var mapper = JsonSupport.newMapper();
        assertEquals(copyOnly, mapper.readValue(mapper.writeValueAsBytes(copyOnly), ExecutionPlan.class));
    }

    @Test
    void explicitlySupportsAnEmptySubsetWithValidFullProvenance() {
        var empty = original.retaining(List.of());
        assertTrue(empty.deliveries().isEmpty());
        assertEquals(original.sourceEvents(), empty.sourceEvents());
        assertThrows(IllegalArgumentException.class, () -> new ExecutionPlan(original.scenarioName(), original.seed(), original.generatorVersion(),
                original.mutations(), original.sourceEvents(), List.of(), original.invariants()));
    }

    @Test
    void subsetSelectionIsOrderedBoundedAndImmutable() {
        assertThrows(IllegalArgumentException.class, () -> original.retaining(List.of(2, 1)));
        assertThrows(IllegalArgumentException.class, () -> original.retaining(List.of(1, 1)));
        assertThrows(IllegalArgumentException.class, () -> original.retaining(List.of(-1)));
        assertThrows(IllegalArgumentException.class, () -> original.retaining(List.of(4)));
        var positions = new ArrayList<>(List.of(1, 2));
        var subset = original.retaining(positions); positions.clear();
        assertEquals(2, subset.deliveries().size());
        assertThrows(UnsupportedOperationException.class, () -> subset.deliveries().clear());
    }

    @Test
    void provenanceRejectsChangedOffsetsFabricatedCopiesReorderingAndChangedMetadata() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> subset(List.of(new DeliveryOccurrence(0, 1, 1, 0)), original)),
                () -> assertThrows(IllegalArgumentException.class, () -> subset(List.of(new DeliveryOccurrence(0, 0, 1, 20)), original)),
                () -> assertThrows(IllegalArgumentException.class, () -> subset(List.of(new DeliveryOccurrence(0, 1, 2, 30), new DeliveryOccurrence(1, 1, 1, 20)), original)),
                () -> assertThrows(IllegalArgumentException.class, () -> subset(List.of(new DeliveryOccurrence(1, 1, 1, 20)), original)),
                () -> assertThrows(IllegalArgumentException.class, () -> subset(original.deliveries(), original.retaining(List.of(0)))),
                () -> assertThrows(IllegalArgumentException.class, () -> new ExecutionPlan("changed", original.seed(), original.generatorVersion(), original.mutations(),
                        original.sourceEvents(), original.deliveries(), original.invariants(), original)));
    }

    @Test
    void legacyJsonRemainsStrictWithoutAnAdditionalRequiredField() throws Exception {
        var mapper = JsonSupport.newMapper();
        String json = mapper.writeValueAsString(original);
        assertFalse(json.contains("originalPlan"));
        assertEquals(original, mapper.readValue(json, ExecutionPlan.class));
        assertThrows(java.io.IOException.class, () -> mapper.readValue(json.replace("\"seed\":42,", ""), ExecutionPlan.class));
        assertThrows(java.io.IOException.class, () -> mapper.readValue("{\"typo\":1," + json.substring(1), ExecutionPlan.class));
    }

    private ExecutionPlan subset(List<DeliveryOccurrence> deliveries, ExecutionPlan parent) {
        return new ExecutionPlan(original.scenarioName(), original.seed(), original.generatorVersion(), original.mutations(),
                original.sourceEvents(), deliveries, original.invariants(), parent);
    }
}

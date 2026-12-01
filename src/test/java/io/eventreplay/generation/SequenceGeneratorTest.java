package io.eventreplay.generation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.eventreplay.core.Event;
import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.scenario.MutationConfig;
import io.eventreplay.scenario.Scenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SequenceGeneratorTest {
    private static final List<Event> EVENTS = OrderEventsExample.events();
    private static final List<Long> SEEDS = List.of(0L, 1L, 42L, 99L, 4096L, 123456789L,
            -987654321L, Long.MIN_VALUE, Long.MAX_VALUE);
    private final SequenceGenerator generator = new SequenceGenerator();

    @Test
    void noMutationsPreserveTheExactInputOrderAndMetadata() {
        Scenario scenario = scenario(42, new MutationConfig(false, 0, 0));
        ExecutionPlan plan = generator.generate(scenario);
        assertEquals("generation example", plan.scenarioName());
        assertEquals(42, plan.seed());
        assertEquals(SequenceGenerator.VERSION, plan.generatorVersion());
        assertEquals(scenario.mutations(), plan.mutations());
        assertEquals(scenario.invariants(), plan.invariants());
        assertEquals(scenario.events(), plan.sourceEvents());
        assertEquals(List.of(new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 0)),
                plan.deliveries());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 42, -1, Long.MIN_VALUE, Long.MAX_VALUE})
    void repeatedGenerationIsDeterministicAndIndependentOfOtherCalls(long seed) {
        Scenario scenario = scenario(seed, new MutationConfig(true, 10, 250));
        ExecutionPlan first = generator.generate(scenario);
        generator.generate(scenario(99, new MutationConfig(true, 100, 1)));
        assertEquals(first, generator.generate(scenario));
        assertEquals(first, new SequenceGenerator().generate(scenario));
    }

    @Test
    void fixedSeedMatchesTheKnownRegressionFixture() throws Exception {
        // Independent java.util.Random draws: copies [1,0], shuffle j [2,2,0], gaps [8,1,2].
        try (var input = getClass().getResourceAsStream("/generation/seed-42-deliveries.json")) {
            assertNotNull(input);
            List<DeliveryOccurrence> expected = new ObjectMapper().readValue(input, new TypeReference<>() { });
            assertEquals(expected, generator.generate(scenario(42, new MutationConfig(true, 2, 10))).deliveries());
        }
    }

    @Test
    void representativeSeedsVaryActualMutationsRatherThanOnlySeedMetadata() {
        var deliveries = new HashSet<List<DeliveryOccurrence>>();
        for (long seed : SEEDS) {
            deliveries.add(generator.generate(scenario(seed, new MutationConfig(true, 10, 250))).deliveries());
        }
        assertTrue(deliveries.size() > 1);
    }

    @Test
    void differentSeedsCanLegitimatelyShareTheSameRandomState() {
        var config = new MutationConfig(true, 2, 10);
        var first = generator.generate(scenario(0, config));
        var alias = generator.generate(scenario(1L << 48, config));
        assertEquals(first.deliveries(), alias.deliveries());
        assertNotEquals(first.seed(), alias.seed());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 100})
    void duplicationAddsExactlyTheRequestedTotalAndPreservesAllOriginals(int copies) {
        for (long seed : SEEDS) {
            var plan = generator.generate(scenario(seed, new MutationConfig(true, copies, 0)));
            assertEquals(EVENTS.size() + copies, plan.deliveries().size());
            assertEquals(copies, plan.deliveries().stream().filter(d -> d.occurrence() > 0).count());
            for (int source = 0; source < EVENTS.size(); source++) {
                int index = source;
                assertEquals(1, plan.deliveries().stream()
                        .filter(d -> d.sourceEventIndex() == index && d.occurrence() == 0).count());
                assertSame(EVENTS.get(source), plan.sourceEvents().get(source));
            }
        }
    }

    @Test
    void noShuffleKeepsOriginalsInOrderAndAppendsSelectedCopies() {
        var plan = generator.generate(scenario(42, new MutationConfig(false, 2, 0)));
        assertEquals(List.of(new DeliveryOccurrence(0, 0, 0, 0), new DeliveryOccurrence(1, 1, 0, 0),
                new DeliveryOccurrence(2, 1, 1, 0), new DeliveryOccurrence(3, 0, 1, 0)), plan.deliveries());
    }

    @Test
    void shufflingPermutesOccurrencesAndMayAlsoLeaveTheOrderUnchanged() {
        var config = new MutationConfig(true, 0, 0);
        var permutations = new HashSet<List<Integer>>();
        for (long seed : SEEDS) {
            var plan = generator.generate(scenario(seed, config));
            var indices = plan.deliveries().stream().map(DeliveryOccurrence::sourceEventIndex).toList();
            assertEquals(java.util.Set.of(0, 1), new HashSet<>(indices));
            permutations.add(indices);
        }
        assertTrue(permutations.contains(List.of(0, 1)));
        assertTrue(permutations.contains(List.of(1, 0)));
    }

    @Test
    void repeatedSourceEventIdentitiesAreNotCollapsed() {
        Event first = EVENTS.getFirst();
        Event sameIdDifferentData = new Event(first.eventId(), first.type(), first.timestamp(), Map.of("orderId", "other"));
        var events = List.of(first, first, sameIdDifferentData);
        var scenario = new Scenario("repeated IDs", 42, events, new MutationConfig(true, 100, 0), List.of("orders.valid"));
        var plan = generator.generate(scenario);
        assertEquals(events, plan.sourceEvents());
        for (int index = 0; index < events.size(); index++) {
            int source = index;
            assertTrue(plan.deliveries().stream().anyMatch(d -> d.sourceEventIndex() == source && d.occurrence() == 0));
        }
        assertNotEquals(plan.sourceEvents().get(0), plan.sourceEvents().get(2));
        assertEquals(plan.sourceEvents().get(0).eventId(), plan.sourceEvents().get(2).eventId());
    }

    @Test
    void delaysAreBoundedGapsWithNonDecreasingCumulativeOffsets() {
        for (long seed : SEEDS) {
            var plan = generator.generate(scenario(seed, new MutationConfig(true, 100, 60_000)));
            long previous = 0;
            assertEquals(0, plan.deliveries().getFirst().offsetMillis());
            for (var delivery : plan.deliveries()) {
                long offset = delivery.offsetMillis();
                assertTrue(offset >= previous);
                assertTrue(offset - previous <= 60_000);
                assertTrue(offset <= ExecutionPlan.MAX_DURATION_MILLIS);
                previous = offset;
            }
        }
    }

    @Test
    void zeroDelayDoesNotAdvanceTheClockEvenWithOtherMutations() {
        for (boolean shuffle : List.of(false, true)) {
            var plan = generator.generate(scenario(42, new MutationConfig(shuffle, 100, 0)));
            assertTrue(plan.deliveries().stream().allMatch(d -> d.offsetMillis() == 0));
        }
    }

    @Test
    void emptyScenariosRemainInvalidUnderTheExistingScenarioContract() {
        assertThrows(IllegalArgumentException.class, () -> new Scenario("empty", 42, List.of(),
                new MutationConfig(false, 0, 0), List.of("orders.valid")));
        assertThrows(IllegalArgumentException.class, () -> new Scenario("empty", 42, List.of(),
                new MutationConfig(true, 100, 60_000), List.of("orders.valid")));
    }

    @Test
    void aSingleSourceCanHaveOneOriginalAndManyDistinctDeliveries() {
        var scenario = new Scenario("single", 42, List.of(EVENTS.getFirst()),
                new MutationConfig(true, 100, 60_000), List.of("orders.valid"));
        var plan = generator.generate(scenario);
        assertEquals(101, plan.deliveries().size());
        assertEquals(101, plan.deliveries().stream().map(DeliveryOccurrence::occurrence).distinct().count());
        assertTrue(plan.deliveries().stream().allMatch(d -> d.sourceEventIndex() == 0));
        var alone = new Scenario("single", 42, scenario.events(), new MutationConfig(true, 0, 60_000), scenario.invariants());
        assertEquals(List.of(new DeliveryOccurrence(0, 0, 0, 0)), generator.generate(alone).deliveries());
    }

    @Test
    void checksLengthAndWorstCaseTimingBeforeGeneratingThePlan() {
        assertEquals(ExecutionPlan.MAX_DELIVERIES, generator.generate(many(10_000, new MutationConfig(false, 0, 0)))
                .deliveries().size());
        assertThrows(IllegalArgumentException.class, () -> generator.generate(many(10_000, new MutationConfig(false, 1, 0))));
        assertThrows(IllegalArgumentException.class, () -> generator.generate(many(10_001, new MutationConfig(false, 0, 0))));
        generator.generate(many(1441, new MutationConfig(false, 0, 60_000))); // Exactly 24 hours worst case.
        assertThrows(IllegalArgumentException.class, () -> generator.generate(many(1442, new MutationConfig(false, 0, 60_000))));
    }

    @Test
    void invalidAndExtremeConfigurationsAreRejectedByTheReusedModel() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, -1, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, Integer.MAX_VALUE, 0)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, 0, -1)),
                () -> assertThrows(IllegalArgumentException.class, () -> new MutationConfig(false, 0, Integer.MAX_VALUE)),
                () -> assertThrows(NullPointerException.class, () -> generator.generate(null)));
    }

    @Test
    void generationDoesNotMutateItsInputsOrExposeMutableOutput() {
        var events = new ArrayList<>(EVENTS);
        var invariants = new ArrayList<>(List.of("orders.valid"));
        var scenario = new Scenario("immutable", 42, events, new MutationConfig(true, 2, 10), invariants);
        var before = new ArrayList<>(scenario.events());
        var plan = generator.generate(scenario);
        events.clear();
        invariants.clear();
        assertEquals(before, scenario.events());
        assertEquals(before, plan.sourceEvents());
        assertThrows(UnsupportedOperationException.class, () -> plan.deliveries().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.sourceEvents().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.invariants().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.sourceEvents().getFirst().payload().clear());
    }

    private static Scenario many(int events, MutationConfig mutations) {
        return new Scenario("bounded", 42, Collections.nCopies(events, EVENTS.getFirst()), mutations, List.of("orders.valid"));
    }

    private static Scenario scenario(long seed, MutationConfig mutations) {
        return new Scenario("generation example", seed, EVENTS, mutations, List.of("orders.valid"));
    }
}

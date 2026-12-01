package io.eventreplay.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventTest {
    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant TIMESTAMP = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void createsAnEventWithoutRestrictingItsBusinessType() {
        Map<String, Object> payload = Map.of("shipmentId", "shipment-demo-001", "delivered", true);
        Event event = new Event(EVENT_ID, "shipment.delivered", TIMESTAMP, payload);

        assertAll(
                () -> assertEquals(EVENT_ID, event.eventId()),
                () -> assertEquals("shipment.delivered", event.type()),
                () -> assertEquals(TIMESTAMP, event.timestamp()),
                () -> assertEquals(payload, event.payload()));
    }

    @Test
    void requiresEveryEnvelopeField() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> new Event(null, "order.created", TIMESTAMP, Map.of())),
                () -> assertThrows(NullPointerException.class,
                        () -> new Event(EVENT_ID, null, TIMESTAMP, Map.of())),
                () -> assertThrows(NullPointerException.class,
                        () -> new Event(EVENT_ID, "order.created", null, Map.of())),
                () -> assertThrows(NullPointerException.class,
                        () -> new Event(EVENT_ID, "order.created", TIMESTAMP, null)));
    }

    @ParameterizedTest
    @EmptySource
    @ValueSource(strings = {" ", "\t\n", "\u2003"})
    void rejectsBlankEventTypes(String type) {
        assertThrows(IllegalArgumentException.class, () -> new Event(EVENT_ID, type, TIMESTAMP, Map.of()));
    }

    @Test
    void allowsEmptyPayloadsAndExplicitHistoricalTimestamps() {
        Event event = new Event(EVENT_ID, "clock.reset", Instant.EPOCH, Map.of());
        assertTrue(event.payload().isEmpty());
        assertEquals(Instant.EPOCH, event.timestamp());
    }

    @ParameterizedTest
    @MethodSource("supportedNumbers")
    void retainsSupportedImmutableNumbers(Number number) {
        assertEquals(number, event(Map.of("value", number)).payload().get("value"));
    }

    static Stream<Number> supportedNumbers() {
        return Stream.of((byte) 1, (short) 2, 3, 4L, 5.5f, 6.5d,
                new BigInteger("123456789012345678901234567890"), new BigDecimal("12.50"));
    }

    @Test
    void preservesNullValuesInMapsAndLists() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("optional", null);
        payload.put("values", Arrays.asList(null, "known"));

        Event event = event(payload);

        assertEquals(payload, event.payload());
        assertTrue(event.payload().containsKey("optional"));
        assertThrows(UnsupportedOperationException.class, () -> event.payload().put("other", null));
    }

    @Test
    void snapshotsTheEntirePayloadAndPreventsMutationThroughAccessors() {
        Map<String, Object> item = new HashMap<>(Map.of("sku", "fictional-notebook", "quantity", 2));
        List<Object> items = new ArrayList<>(List.of(item));
        Map<String, Object> order = new HashMap<>(Map.of("items", items));
        Map<String, Object> payload = new HashMap<>(Map.of("orderId", "order-demo-001", "order", order));
        Event event = event(payload);
        Event original = event(Map.of("orderId", "order-demo-001",
                "order", Map.of("items", List.of(Map.of("sku", "fictional-notebook", "quantity", 2)))));
        int hashBeforeMutation = event.hashCode();
        var events = new HashSet<>(List.of(event));

        payload.clear();
        order.clear();
        items.clear();
        item.put("quantity", 99);

        assertEquals(original, event);
        assertEquals(hashBeforeMutation, event.hashCode());
        assertTrue(events.contains(original));

        Map<?, ?> savedOrder = (Map<?, ?>) event.payload().get("order");
        List<?> savedItems = (List<?>) savedOrder.get("items");
        Map<?, ?> savedItem = (Map<?, ?>) savedItems.getFirst();
        assertAll(
                () -> assertThrows(UnsupportedOperationException.class, () -> event.payload().clear()),
                () -> assertThrows(UnsupportedOperationException.class, () -> savedOrder.remove("items")),
                () -> assertThrows(UnsupportedOperationException.class, () -> savedItems.remove(0)),
                () -> assertThrows(UnsupportedOperationException.class,
                        () -> savedItem.entrySet().iterator().next().setValue(null)));
    }

    @Test
    void allowsSharedContainersWithoutMistakingThemForCycles() {
        List<Object> shared = new ArrayList<>(List.of("fictional-notebook"));
        Event event = event(Map.of("first", shared, "second", shared));
        shared.clear();

        assertEquals(List.of("fictional-notebook"), event.payload().get("first"));
        assertEquals(event.payload().get("first"), event.payload().get("second"));
    }

    @Test
    void rejectsCyclicMapsListsAndMixedContainers() {
        Map<String, Object> cyclicMap = new HashMap<>();
        cyclicMap.put("self", cyclicMap);
        List<Object> cyclicList = new ArrayList<>();
        cyclicList.add(cyclicList);
        Map<String, Object> mixed = new HashMap<>();
        mixed.put("items", List.of(mixed));

        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> event(cyclicMap)),
                () -> assertThrows(IllegalArgumentException.class, () -> event(Map.of("items", cyclicList))),
                () -> assertThrows(IllegalArgumentException.class, () -> event(mixed)));
    }

    @Test
    void rejectsNullOrNonStringMapKeysAtEveryLevel() {
        Map<String, Object> nullKey = new HashMap<>();
        nullKey.put(null, "invalid");
        Map<Object, Object> nested = new HashMap<>();
        nested.put(42, "invalid");

        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> event(nullKey)),
                () -> assertThrows(IllegalArgumentException.class, () -> event(Map.of("nested", nested))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> event(Map.of("nested", List.of(nested)))));
    }

    @ParameterizedTest
    @MethodSource("unsupportedValues")
    void rejectsValuesThatCannotBeSafelyRetained(Object value) {
        assertThrows(IllegalArgumentException.class,
                () -> event(Map.of("nested", List.of(Map.of("value", value)))));
    }

    static Stream<Arguments> unsupportedValues() {
        return Stream.<Object>of(new Date(0), new AtomicInteger(1), new StringBuilder("mutable"),
                new int[] {1, 2}, new Object[] {"value"}, java.util.Set.of("value"),
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                new BigDecimal("1") { }, new BigInteger("1") { })
                // Keep Object[] as one payload value, rather than JUnit's argument tuple.
                .map(value -> Arguments.of(value));
    }

    @Test
    void equalRecordsHaveEqualHashesRegardlessOfMapInsertionOrder() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", "order-demo-001");
        payload.put("quantity", 2);
        Map<String, Object> reversed = new LinkedHashMap<>();
        reversed.put("quantity", 2);
        reversed.put("orderId", "order-demo-001");

        Event first = event(payload);
        Event copy = event(reversed);

        assertEquals(first, copy);
        assertEquals(first.hashCode(), copy.hashCode());
        assertEquals(1, new HashSet<>(List.of(first, copy)).size());
    }

    @Test
    void eventsForTheSameBusinessObjectHaveDistinctEventIdentities() {
        Map<String, Object> payload = Map.of("orderId", "order-demo-001");
        Event first = event(payload);
        Event second = new Event(UUID.fromString("00000000-0000-4000-8000-000000000002"),
                first.type(), TIMESTAMP, payload);

        assertEquals(first.payload().get("orderId"), second.payload().get("orderId"));
        assertNotEquals(first.eventId(), second.eventId());
        assertNotEquals(first, second);
        assertEquals(2, new HashSet<>(List.of(first, second)).size());
    }

    @Test
    void theSameEventIdDoesNotMakeDifferentRecordContentsEqual() {
        Event original = event(Map.of("orderId", "order-demo-001"));
        assertAll(
                () -> assertNotEquals(original,
                        new Event(EVENT_ID, "order.cancelled", TIMESTAMP, original.payload())),
                () -> assertNotEquals(original,
                        new Event(EVENT_ID, original.type(), TIMESTAMP.plusSeconds(1), original.payload())),
                () -> assertNotEquals(original, event(Map.of("orderId", "order-demo-002"))));
    }

    private static Event event(Map<String, Object> payload) {
        return new Event(EVENT_ID, "order.created", TIMESTAMP, payload);
    }
}

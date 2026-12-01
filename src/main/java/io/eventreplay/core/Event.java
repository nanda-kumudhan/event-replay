package io.eventreplay.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * An immutable event envelope. The event ID identifies this event; business IDs
 * such as orderId belong in the payload. Record equality compares every field.
 *
 * <p>Payloads support string-keyed maps, lists, strings, booleans, null, and the
 * standard immutable numeric types (with finite floats and doubles). Containers
 * are copied recursively. Cycles and other value types are rejected.
 */
public record Event(UUID eventId, String type, Instant timestamp, Map<String, Object> payload) {

    public Event {
        Objects.requireNonNull(eventId, "eventId is required");
        Objects.requireNonNull(type, "type is required");
        if (type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        Objects.requireNonNull(timestamp, "timestamp is required");
        Objects.requireNonNull(payload, "payload is required");
        payload = copyMap(payload, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static Map<String, Object> copyMap(Map<?, ?> source, Set<Object> ancestors) {
        if (!ancestors.add(source)) {
            throw new IllegalArgumentException("payload must not contain cycles");
        }
        try {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (var entry : source.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("payload map keys must be non-null strings");
                }
                copy.put(key, copyValue(entry.getValue(), ancestors));
            }
            // These wrappers preserve JSON-like null values, unlike Map.copyOf/List.copyOf.
            return Collections.unmodifiableMap(copy);
        } finally {
            ancestors.remove(source);
        }
    }

    private static Object copyValue(Object value, Set<Object> ancestors) {
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Number number && isSupportedNumber(number)) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            return copyMap(map, ancestors);
        }
        if (value instanceof List<?> list) {
            if (!ancestors.add(list)) {
                throw new IllegalArgumentException("payload must not contain cycles");
            }
            try {
                List<Object> copy = new ArrayList<>(list.size());
                for (Object item : list) {
                    copy.add(copyValue(item, ancestors));
                }
                return Collections.unmodifiableList(copy);
            } finally {
                ancestors.remove(list);
            }
        }
        throw new IllegalArgumentException("unsupported payload value type: " + value.getClass().getName());
    }

    private static boolean isSupportedNumber(Number number) {
        // Exact classes exclude mutable Number implementations and subclasses.
        Class<?> type = number.getClass();
        return type == Byte.class || type == Short.class || type == Integer.class || type == Long.class
                || type == BigInteger.class || type == BigDecimal.class
                || (type == Float.class && Float.isFinite(number.floatValue()))
                || (type == Double.class && Double.isFinite(number.doubleValue()));
    }
}

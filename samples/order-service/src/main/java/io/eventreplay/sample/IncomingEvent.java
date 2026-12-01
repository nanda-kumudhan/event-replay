package io.eventreplay.sample;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/** The sample's wire DTO; it does not depend on the EventReplay framework. */
public record IncomingEvent(UUID eventId, String type, Instant timestamp, JsonNode payload) {
    public IncomingEvent {
        if (eventId == null || type == null || type.isBlank() || timestamp == null
                || payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("eventId, non-blank type, ISO-8601 timestamp and object payload are required");
        }
        payload = payload.deepCopy();
    }

    @Override
    public JsonNode payload() {
        return payload.deepCopy();
    }
}

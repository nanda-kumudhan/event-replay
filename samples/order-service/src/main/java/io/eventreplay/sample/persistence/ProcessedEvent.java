package io.eventreplay.sample.persistence;

import io.eventreplay.sample.IncomingEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "processed_events")
public class ProcessedEvent {
    @Id @Column(name = "event_id", updatable = false)
    private UUID eventId;
    @Column(name = "event_type", nullable = false, columnDefinition = "text", updatable = false)
    private String type;
    @Column(name = "event_timestamp", nullable = false, columnDefinition = "text", updatable = false)
    private String timestamp;
    @Column(nullable = false, columnDefinition = "text", updatable = false)
    private String payload;
    @Column(name = "order_id", nullable = false, length = 128, updatable = false)
    private String orderId;

    protected ProcessedEvent() { }

    public ProcessedEvent(IncomingEvent event, String orderId, JsonMapper mapper) {
        eventId = event.eventId();
        type = event.type();
        timestamp = event.timestamp().toString();
        payload = mapper.writeValueAsString(event.payload());
        this.orderId = orderId;
    }

    public IncomingEvent snapshot(JsonMapper mapper) {
        return new IncomingEvent(eventId, type, Instant.parse(timestamp), mapper.readTree(payload));
    }
}

package io.eventreplay.execution;

import io.eventreplay.core.Event;

import java.net.URI;
import java.time.Duration;

/** A single attempt. Implementations must honour its budget and must not retry uncertain delivery. */
public interface EventTransport {
    URI endpoint();
    TransportResult send(Event event, Duration timeout) throws InterruptedException;
}

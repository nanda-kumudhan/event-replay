package io.eventreplay.execution;

public enum DeliveryOutcome {
    SUCCESS, HTTP_REJECTED, TRANSPORT_FAILURE, TIMED_OUT, INTERRUPTED, NOT_ATTEMPTED
}

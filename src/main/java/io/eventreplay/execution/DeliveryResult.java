package io.eventreplay.execution;

import io.eventreplay.generation.DeliveryOccurrence;

import java.util.Objects;

public record DeliveryResult(DeliveryOccurrence delivery, DeliveryOutcome outcome, Integer httpStatus,
                             Long startedOffsetNanos, Long finishedOffsetNanos, String responseBody, String error) {
    public DeliveryResult {
        Objects.requireNonNull(delivery, "delivery is required");
        Objects.requireNonNull(outcome, "outcome is required");
        Objects.requireNonNull(responseBody, "responseBody is required");
        if (responseBody.length() > ExecutionOptions.MAX_RESPONSE_BYTES) {
            throw new IllegalArgumentException("response body exceeds the capture limit");
        }
        if (outcome == DeliveryOutcome.NOT_ATTEMPTED) {
            if (startedOffsetNanos != null || finishedOffsetNanos != null || httpStatus != null) {
                throw new IllegalArgumentException("unattempted deliveries have no actual timings or HTTP status");
            }
        } else if (startedOffsetNanos == null || finishedOffsetNanos == null
                || startedOffsetNanos < 0 || finishedOffsetNanos < startedOffsetNanos) {
            throw new IllegalArgumentException("attempt timings must be non-negative and ordered");
        }
    }
}

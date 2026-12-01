package io.eventreplay.execution;

import java.util.Objects;

public record TransportResult(DeliveryOutcome outcome, Integer httpStatus, String responseBody, String error) {
    public TransportResult {
        Objects.requireNonNull(outcome, "outcome is required");
        Objects.requireNonNull(responseBody, "responseBody is required");
        if (responseBody.length() > ExecutionOptions.MAX_RESPONSE_BYTES) {
            throw new IllegalArgumentException("response body exceeds the capture limit");
        }
        if (outcome == DeliveryOutcome.NOT_ATTEMPTED || outcome == DeliveryOutcome.INTERRUPTED) {
            throw new IllegalArgumentException("transport results must describe a completed attempt");
        }
        if (httpStatus != null && (httpStatus < 100 || httpStatus > 999)) {
            throw new IllegalArgumentException("invalid HTTP status");
        }
        if (outcome == DeliveryOutcome.SUCCESS && (httpStatus == null || httpStatus < 200 || httpStatus >= 300)) {
            throw new IllegalArgumentException("successful delivery requires a 2xx status");
        }
        if (outcome == DeliveryOutcome.HTTP_REJECTED && (httpStatus == null || httpStatus >= 200 && httpStatus < 300)) {
            throw new IllegalArgumentException("HTTP rejection requires a non-2xx status");
        }
        if (outcome != DeliveryOutcome.SUCCESS && (error == null || error.isBlank())) {
            throw new IllegalArgumentException("failed attempts require error details");
        }
    }
}

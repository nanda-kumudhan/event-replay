package io.eventreplay.execution;

import io.eventreplay.generation.ExecutionPlan;

import java.time.Duration;
import java.util.Objects;

public record ExecutionOptions(Duration connectionTimeout, Duration requestTimeout, Duration overallTimeout,
                               int maxResponseBytes, int maxDeliveries) {
    public static final int MAX_RESPONSE_BYTES = 8192;

    public ExecutionOptions {
        checkTimeout(connectionTimeout, Duration.ofMinutes(5), "connectionTimeout");
        checkTimeout(requestTimeout, Duration.ofMinutes(5), "requestTimeout");
        checkTimeout(overallTimeout, Duration.ofDays(2), "overallTimeout");
        if (maxResponseBytes < 1 || maxResponseBytes > MAX_RESPONSE_BYTES) {
            throw new IllegalArgumentException("maxResponseBytes must be between 1 and " + MAX_RESPONSE_BYTES);
        }
        if (maxDeliveries < 1 || maxDeliveries > ExecutionPlan.MAX_DELIVERIES) {
            throw new IllegalArgumentException("maxDeliveries must be between 1 and " + ExecutionPlan.MAX_DELIVERIES);
        }
    }

    public static ExecutionOptions defaults() {
        return new ExecutionOptions(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMinutes(1),
                MAX_RESPONSE_BYTES, ExecutionPlan.MAX_DELIVERIES);
    }

    private static void checkTimeout(Duration timeout, Duration maximum, String field) {
        Objects.requireNonNull(timeout, field + " is required");
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(field + " must be positive and at most " + maximum);
        }
    }
}

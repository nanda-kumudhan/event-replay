package io.eventreplay.generation;

/** A delivery references sourceEvents by index; occurrence zero is the original delivery. */
public record DeliveryOccurrence(int position, int sourceEventIndex, int occurrence, long offsetMillis) {
    public DeliveryOccurrence {
        if (position < 0 || sourceEventIndex < 0 || occurrence < 0) {
            throw new IllegalArgumentException("position, sourceEventIndex and occurrence must be non-negative");
        }
        if (offsetMillis < 0 || offsetMillis > ExecutionPlan.MAX_DURATION_MILLIS) {
            throw new IllegalArgumentException("offsetMillis must be between 0 and " + ExecutionPlan.MAX_DURATION_MILLIS);
        }
    }
}

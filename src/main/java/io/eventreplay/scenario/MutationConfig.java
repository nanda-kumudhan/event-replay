package io.eventreplay.scenario;

/** Duplicate count is sequence-wide; maximum delay bounds each inter-delivery gap. */
public record MutationConfig(boolean shuffle, int duplicateCount, int maxDelayMillis) {
    public MutationConfig {
        if (duplicateCount < 0 || duplicateCount > 100) {
            throw new IllegalArgumentException("duplicateCount must be between 0 and 100");
        }
        if (maxDelayMillis < 0 || maxDelayMillis > 60_000) {
            throw new IllegalArgumentException("maxDelayMillis must be between 0 and 60000");
        }
    }
}

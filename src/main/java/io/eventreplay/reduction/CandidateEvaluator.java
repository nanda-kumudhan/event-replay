package io.eventreplay.reduction;

import io.eventreplay.generation.ExecutionPlan;
import java.time.Duration;

/** Every invocation must use equivalent fresh state, honour its entire budget and clean up before returning. */
@FunctionalInterface
public interface CandidateEvaluator {
    CandidateResult evaluate(ExecutionPlan candidate, Duration budget) throws Exception;

    /** Null disables caching. A supplied context promises equivalent initial state and execution configuration. */
    default Context cacheContext() { return null; }

    record Context(String initialState, String executionConfiguration) {
        public Context {
            if (initialState == null || initialState.isBlank() || executionConfiguration == null || executionConfiguration.isBlank()) {
                throw new IllegalArgumentException("cache context must identify initial state and execution configuration");
            }
        }
    }
}

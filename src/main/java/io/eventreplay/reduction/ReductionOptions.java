package io.eventreplay.reduction;

import java.time.Duration;
import java.util.Objects;

public record ReductionOptions(int maxEvaluations, Duration totalTimeout, Duration candidateTimeout,
                               int originalVerifications, int finalVerifications) {
    public ReductionOptions {
        if (maxEvaluations < 1 || maxEvaluations > 10_000 || originalVerifications < 1 || originalVerifications > 10
                || finalVerifications < 0 || finalVerifications > 10) {
            throw new IllegalArgumentException("limits: 1–10000 evaluations, 1–10 original runs and 0–10 additional final runs");
        }
        Objects.requireNonNull(totalTimeout); Objects.requireNonNull(candidateTimeout);
        if (totalTimeout.isNegative() || totalTimeout.isZero() || totalTimeout.compareTo(Duration.ofDays(2)) > 0
                || candidateTimeout.isNegative() || candidateTimeout.isZero() || candidateTimeout.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("timeouts must be positive; maximum 2 days total and 5 minutes per candidate");
        }
    }
    public static ReductionOptions defaults() {
        return new ReductionOptions(200, Duration.ofMinutes(5), Duration.ofSeconds(10), 2, 2);
    }
}

package io.eventreplay.example.orders;

import java.time.Duration;
import java.util.Objects;

public record InspectionOptions(Duration connectionTimeout, Duration requestTimeout, Duration overallTimeout,
                                 int maxEntities, int maxResponseBytes) {
    public InspectionOptions {
        for (var timeout : new Duration[] {connectionTimeout, requestTimeout, overallTimeout}) {
            Objects.requireNonNull(timeout, "inspection timeout is required");
            if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofMinutes(5)) > 0) {
                throw new IllegalArgumentException("inspection timeouts must be positive and at most 5 minutes");
            }
        }
        if (maxEntities < 1 || maxEntities > 1000 || maxResponseBytes < 1 || maxResponseBytes > 8192) {
            throw new IllegalArgumentException("inspection limits: 1–1000 entities and 1–8192 response bytes");
        }
    }
    public static InspectionOptions defaults() {
        return new InspectionOptions(Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(30), 200, 8192);
    }
}

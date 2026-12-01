package io.eventreplay.execution;

import io.eventreplay.generation.ExecutionPlan;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/** Contains the input plan and one result for every occurrence, including those not attempted. */
public record ExecutionReport(ExecutionPlan plan, URI endpoint, ExecutionOptions options, Status status,
                              long elapsedNanos, List<DeliveryResult> deliveries, String terminationDetail) {
    public enum Status { COMPLETED, TRANSPORT_FAILED, TIMED_OUT, INTERRUPTED, LIMIT_REACHED }

    public ExecutionReport {
        Objects.requireNonNull(plan, "plan is required");
        Objects.requireNonNull(endpoint, "endpoint is required");
        Objects.requireNonNull(options, "options is required");
        Objects.requireNonNull(status, "status is required");
        deliveries = List.copyOf(deliveries);
        if (elapsedNanos < 0 || deliveries.size() != plan.deliveries().size()) {
            throw new IllegalArgumentException("report requires non-negative elapsed time and a result for every occurrence");
        }
        long previousFinish = 0;
        for (int i = 0; i < deliveries.size(); i++) {
            var result = deliveries.get(i);
            if (!result.delivery().equals(plan.deliveries().get(i))) {
                throw new IllegalArgumentException("results must retain the input plan's occurrence order");
            }
            if (result.startedOffsetNanos() != null) {
                if (result.startedOffsetNanos() < previousFinish || result.finishedOffsetNanos() > elapsedNanos) {
                    throw new IllegalArgumentException("actual delivery timings must be sequential and within the execution");
                }
                previousFinish = result.finishedOffsetNanos();
            }
        }
    }
}

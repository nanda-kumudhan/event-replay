package io.eventreplay.invariant;

import io.eventreplay.execution.ExecutionReport;
import java.io.IOException;

@FunctionalInterface
public interface StateInspector<S> {
    S inspect(ExecutionReport execution) throws IOException, InterruptedException;
}

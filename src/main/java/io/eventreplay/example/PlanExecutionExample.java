package io.eventreplay.example;

import io.eventreplay.core.JsonSupport;
import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.HttpEventTransport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.generation.ExecutionPlan;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Executes an existing JSON plan; YAML parsing and mutation generation happen separately. */
public final class PlanExecutionExample {
    static final int MAX_PLAN_BYTES = 8 * 1_048_576;
    private PlanExecutionExample() { }

    public static void main(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("usage: PlanExecutionExample <plan.json> <local-endpoint> [overallTimeoutMillis]");
        }
        var defaults = ExecutionOptions.defaults();
        var options = args.length == 2 ? defaults : new ExecutionOptions(defaults.connectionTimeout(),
                defaults.requestTimeout(), Duration.ofMillis(Long.parseLong(args[2])),
                defaults.maxResponseBytes(), defaults.maxDeliveries());
        var plan = readPlan(Path.of(args[0]));
        try (var transport = new HttpEventTransport(URI.create(args[1]), options)) {
            var report = new PlanExecutor().execute(plan, transport, options);
            System.out.println(JsonSupport.newMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
            ConsoleSummary.execution(report, System.err);
        }
    }

    static ExecutionPlan readPlan(Path path) throws IOException {
        byte[] bytes;
        try (var input = Files.newInputStream(path)) { bytes = input.readNBytes(MAX_PLAN_BYTES + 1); }
        if (bytes.length > MAX_PLAN_BYTES) throw new IOException("plan exceeds 8 MiB: " + path);
        return JsonSupport.newMapper().readValue(bytes, ExecutionPlan.class);
    }
}

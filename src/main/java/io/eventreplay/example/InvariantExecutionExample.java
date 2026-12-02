package io.eventreplay.example;

import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.orders.InspectionOptions;
import io.eventreplay.example.orders.OrderInvariants;
import io.eventreplay.example.orders.OrderServiceInspector;
import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.HttpEventTransport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.invariant.InvariantExecutor;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

/** Replay a saved plan and check the fictional order service's final state. */
public final class InvariantExecutionExample {
    private InvariantExecutionExample() { }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("usage: InvariantExecutionExample <plan.json> <local-origin-ending-in-/>");
        var plan = PlanExecutionExample.readPlan(Path.of(args[0]));
        var registry = OrderInvariants.registry();
        registry.resolve(plan.invariants());
        URI origin = URI.create(args[1]);
        var options = ExecutionOptions.defaults();
        try (var inspector = new OrderServiceInspector(origin, InspectionOptions.defaults());
             var transport = new HttpEventTransport(origin.resolve("events"), options)) {
            var report = new InvariantExecutor<>(new PlanExecutor(), registry, inspector).execute(plan, transport, options);
            System.out.println(JsonSupport.newMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
            ConsoleSummary.invariants(report, System.err);
        }
    }
}

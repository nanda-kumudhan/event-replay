package io.eventreplay.generation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.eventreplay.core.Event;
import io.eventreplay.scenario.MutationConfig;

import java.io.IOException;
import java.util.List;

/** Keeps legacy seven-field plans strict while permitting optional, validated subset provenance. */
public final class ExecutionPlanDeserializer extends StdDeserializer<ExecutionPlan> {
    public ExecutionPlanDeserializer() { super(ExecutionPlan.class); }

    private record Fields(String scenarioName, long seed, String generatorVersion, MutationConfig mutations,
                          List<Event> sourceEvents, List<DeliveryOccurrence> deliveries, List<String> invariants) { }

    @Override public ExecutionPlan deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        // Use the enclosing context: a nested plan's following report fields are not trailing documents.
        var tree = context.readTree(parser);
        if (!(tree instanceof ObjectNode object)) throw JsonMappingException.from(parser, "execution plan must be an object");
        var origin = object.remove("originalPlan");
        var fields = context.readTreeAsValue(object, Fields.class);
        var original = origin == null || origin.isNull() ? null : context.readTreeAsValue(origin, ExecutionPlan.class);
        try {
            return new ExecutionPlan(fields.scenarioName(), fields.seed(), fields.generatorVersion(), fields.mutations(),
                    fields.sourceEvents(), fields.deliveries(), fields.invariants(), original);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw JsonMappingException.from(parser, exception.getMessage(), exception);
        }
    }
}

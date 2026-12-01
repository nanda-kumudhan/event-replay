package io.eventreplay.example;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.scenario.Scenario;
import io.eventreplay.scenario.ScenarioLoader;

import java.io.IOException;
import java.nio.file.Path;

/** Prints a complete plan as JSON without delivering events or waiting. */
public final class SequenceGenerationExample {
    private SequenceGenerationExample() { }

    public static void main(String[] args) throws IOException {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("usage: SequenceGenerationExample <scenario.yaml> [seed]");
        }
        Scenario scenario = new ScenarioLoader().load(Path.of(args[0]));
        if (args.length == 2) {
            scenario = new Scenario(scenario.name(), Long.parseLong(args[1]), scenario.events(),
                    scenario.mutations(), scenario.invariants());
        }
        var plan = new SequenceGenerator().generate(scenario);
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        System.out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(plan));
    }
}

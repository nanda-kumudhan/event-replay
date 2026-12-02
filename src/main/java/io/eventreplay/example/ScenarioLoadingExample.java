package io.eventreplay.example;

import io.eventreplay.scenario.Scenario;
import io.eventreplay.scenario.ScenarioLoader;

import java.io.IOException;
import java.nio.file.Path;

public final class ScenarioLoadingExample {
    private ScenarioLoadingExample() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: ScenarioLoadingExample <scenario.yaml>");
        }
        Scenario scenario = new ScenarioLoader().load(Path.of(args[0]));
        System.out.println("SCENARIO " + scenario.name());
        System.out.println("         seed=" + scenario.seed() + "  events=" + scenario.events().size());
        for (int i = 0; i < scenario.events().size(); i++) {
            var event = scenario.events().get(i);
            System.out.println("         [" + i + "] " + event.type() + "  " + event.eventId());
        }
        System.out.println("MUTATE   shuffle=" + scenario.mutations().shuffle() + "  duplicates="
                + scenario.mutations().duplicateCount() + "  max-gap=" + scenario.mutations().maxDelayMillis() + " ms");
        System.out.println("CHECKS   " + String.join(", ", scenario.invariants()));
    }
}

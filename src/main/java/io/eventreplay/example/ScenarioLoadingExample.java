package io.eventreplay.example;

import io.eventreplay.scenario.Scenario;
import io.eventreplay.scenario.ScenarioLoader;

import java.io.IOException;
import java.nio.file.Path;

/** Prints parsed configuration without applying mutations or delivering events. */
public final class ScenarioLoadingExample {
    private ScenarioLoadingExample() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: ScenarioLoadingExample <scenario.yaml>");
        }
        Scenario scenario = new ScenarioLoader().load(Path.of(args[0]));
        System.out.println("Scenario: " + scenario.name());
        System.out.println("Seed: " + scenario.seed());
        System.out.println("Events: " + scenario.events().size());
        scenario.events().forEach(System.out::println);
        System.out.println("Mutations: " + scenario.mutations());
        System.out.println("Invariants: " + scenario.invariants());
    }
}

package io.eventreplay.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SequenceGenerationExampleTest {
    @Test
    void separateJvmRunsOfTheYamlExampleProduceIdenticalJsonAndKnownDeliveries() throws Exception {
        String first = runExample("42");
        assertEquals(first, runExample("42"));
        JsonNode plan = new ObjectMapper().readTree(first);
        assertEquals("fictional order and payment", plan.get("scenarioName").asText());
        assertEquals("java-random-v1", plan.get("generatorVersion").asText());
        assertEquals(42, plan.get("seed").asLong());
        assertEquals(2, plan.get("sourceEvents").size());
        assertEquals(3, plan.get("deliveries").size());
        for (int position = 0; position < 3; position++) {
            JsonNode delivery = plan.get("deliveries").get(position);
            assertEquals(position, delivery.get("position").asInt());
            assertEquals(List.of(0, 1, 1).get(position).intValue(), delivery.get("sourceEventIndex").asInt());
            assertEquals(List.of(0, 0, 1).get(position).intValue(), delivery.get("occurrence").asInt());
            assertEquals(List.of(0L, 63L, 98L).get(position).longValue(), delivery.get("offsetMillis").asLong());
        }
        assertTrue(plan.get("sourceEvents").get(0).get("payload").get("note").isNull());
        assertEquals("blue", plan.get("sourceEvents").get(0).get("payload")
                .get("items").get(0).get("attributes").get("colour").asText());
    }

    @Test
    void optionalSeedChangesOnlyTheLoadedScenarioCopy() throws Exception {
        var mapper = new ObjectMapper();
        var different = mapper.readTree(runExample("4096"));
        assertEquals(4096, different.get("seed").asLong());
        assertEquals(0, different.get("deliveries").get(2).get("sourceEventIndex").asInt());
        assertEquals(42, mapper.readTree(runExample()).get("seed").asLong());
    }

    @Test
    void validatesExampleArguments() {
        assertThrows(IllegalArgumentException.class, () -> SequenceGenerationExample.main(new String[0]));
        assertThrows(IllegalArgumentException.class,
                () -> SequenceGenerationExample.main(new String[] {"file", "42", "unexpected"}));
    }

    private static String runExample(String... seed) throws Exception {
        var command = new java.util.ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                SequenceGenerationExample.class.getName(), "examples/order-payment.yaml"));
        command.addAll(List.of(seed));
        Process process = new ProcessBuilder(command).start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "example process timed out");
            String error = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), error);
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly();
        }
    }
}

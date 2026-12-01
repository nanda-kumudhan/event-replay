package io.eventreplay.example;

import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.Event;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.execution.DeliveryOutcome;
import io.eventreplay.execution.ExecutionReport;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.scenario.ScenarioLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlanExecutionExampleTest {
    @TempDir Path directory;

    @Test
    void executableReadsSavedPlanAndPrintsAnImmutableReport() throws Exception {
        var mapper = JsonSupport.newMapper();
        var plan = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment-capture.yaml")));
        Path saved = directory.resolve("plan.json");
        byte[] original = mapper.writeValueAsBytes(plan);
        Files.write(saved, original);
        var received = new java.util.concurrent.CopyOnWriteArrayList<Event>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/events", exchange -> {
            received.add(mapper.readValue(exchange.getRequestBody().readAllBytes(), Event.class));
            byte[] body = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        Process process = null;
        try {
            Path output = directory.resolve("report.json");
            Path error = directory.resolve("error.txt");
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), PlanExecutionExample.class.getName(), saved.toString(),
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/events", "10000")
                    .redirectOutput(output.toFile()).redirectError(error.toFile()).start();
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), Files.readString(error));
            var report = mapper.readValue(Files.readAllBytes(output), ExecutionReport.class);
            assertEquals(plan, report.plan());
            assertEquals(ExecutionReport.Status.COMPLETED, report.status());
            assertEquals(List.of("order.created", "payment.authorised", "payment.captured", "payment.captured"),
                    received.stream().map(Event::type).toList());
            assertEquals(received.get(2), received.get(3));
            for (var result : report.deliveries()) {
                assertEquals(DeliveryOutcome.SUCCESS, result.outcome());
                assertTrue(result.startedOffsetNanos() >= result.delivery().offsetMillis() * 1_000_000L);
            }
            assertArrayEquals(original, Files.readAllBytes(saved));
        } finally {
            if (process != null) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
            server.stop(0);
        }
    }

    @Test
    void outOfOrderFixtureActuallyPlacesCaptureAndAuthorisationBeforeOrder() throws Exception {
        var plan = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment-out-of-order.yaml")));
        assertEquals(List.of(2, 1, 0), plan.deliveries().stream().map(d -> d.sourceEventIndex()).toList());
    }

    @Test
    void rejectsOversizedSavedPlan() throws Exception {
        Path path = directory.resolve("large.json");
        Files.writeString(path, " ".repeat(PlanExecutionExample.MAX_PLAN_BYTES + 1));
        assertTrue(assertThrows(IOException.class, () -> PlanExecutionExample.readPlan(path)).getMessage().contains("8 MiB"));
    }

    @Test
    void rejectsUnknownDuplicateMissingAndMalformedPlanFields() throws Exception {
        var plan = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment.yaml")));
        String valid = JsonSupport.newMapper().writeValueAsString(plan);
        List<String> invalid = List.of("{\"typo\":1," + valid.substring(1), "{\"seed\":42," + valid.substring(1),
                valid.replace("\"seed\":42,", ""), valid.replace("\"seed\":42", "\"seed\":null"), "{invalid",
                valid + " {}", valid.replace("\"seed\":42", "\"seed\":" + "1".repeat(129)),
                valid.replace("\"note\":null", "\"note\":" + "[".repeat(65) + "0" + "]".repeat(65)));
        Path path = directory.resolve("invalid.json");
        for (String input : invalid) {
            Files.writeString(path, input);
            assertThrows(IOException.class, () -> PlanExecutionExample.readPlan(path), input.substring(0, Math.min(input.length(), 100)));
        }
    }

    @Test
    void validatesCommandArguments() {
        assertThrows(IllegalArgumentException.class, () -> PlanExecutionExample.main(new String[0]));
        assertThrows(IllegalArgumentException.class, () -> PlanExecutionExample.main(new String[] {"file"}));
        assertThrows(IllegalArgumentException.class, () -> PlanExecutionExample.main(new String[] {"file", "uri", "0"}));
        assertThrows(IllegalArgumentException.class, () -> PlanExecutionExample.main(new String[] {"file", "uri", "1", "extra"}));
    }
}

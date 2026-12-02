package io.eventreplay.example;

import com.sun.net.httpserver.HttpServer;
import io.eventreplay.core.JsonSupport;
import io.eventreplay.example.orders.FaultyFixtureExample;
import io.eventreplay.example.orders.FaultyOrderServiceFixture;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.invariant.InvariantExecutionReport;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.scenario.ScenarioLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class InvariantExecutionExampleTest {
    @TempDir Path directory;

    @ParameterizedTest
    @EnumSource(FaultyOrderServiceFixture.Fault.class)
    void savedPlanWorkflowPrintsActualCombinedReportsForLabelledFixtures(FaultyOrderServiceFixture.Fault fault) throws Exception {
        var generated = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment-capture.yaml")));
        var plan = new ExecutionPlan(generated.scenarioName(), generated.seed(), "saved-fixture-version", generated.mutations(),
                generated.sourceEvents(), generated.deliveries(), generated.invariants());
        Path file = directory.resolve("plan.json");
        byte[] original = JsonSupport.newMapper().writeValueAsBytes(plan);
        Files.write(file, original);
        Path output = directory.resolve("report.json");
        Path error = directory.resolve("fixture.txt");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FaultyFixtureExample.class.getName(), fault.name(), file.toString())
                .redirectOutput(output.toFile()).redirectError(error.toFile()).start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), Files.readString(error));
            assertTrue(Files.readString(error).contains("deliberately faulty test fixture"));
            var report = JsonSupport.newMapper().readValue(Files.readAllBytes(output), InvariantExecutionReport.class);
            assertEquals(fault == FaultyOrderServiceFixture.Fault.UNAVAILABLE_STATE ? InvariantStatus.INCONCLUSIVE : InvariantStatus.VIOLATION, report.status());
            assertTrue(Files.readString(error).contains("CHECKS   " + report.status()));
            assertTrue(Files.readString(error).contains("REPLAY   COMPLETED"));
            assertEquals(plan, report.execution().plan());
            assertArrayEquals(original, Files.readAllBytes(file));
        } finally { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
    }

    @Test
    void unknownInvariantInSavedPlanIsRejectedBeforeAnyHttpRequest() throws Exception {
        var generated = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment-capture.yaml")));
        var plan = new ExecutionPlan(generated.scenarioName(), generated.seed(), generated.generatorVersion(), generated.mutations(),
                generated.sourceEvents(), generated.deliveries(), List.of("orders.payment-consistent", "payments.typo"));
        Path file = directory.resolve("unknown.json");
        Files.write(file, JsonSupport.newMapper().writeValueAsBytes(plan));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> { requests.incrementAndGet(); exchange.close(); });
        server.start();
        try {
            var error = assertThrows(IllegalArgumentException.class, () -> InvariantExecutionExample.main(new String[] {
                    file.toString(), "http://127.0.0.1:" + server.getAddress().getPort() + "/"}));
            assertTrue(error.getMessage().contains("payments.typo"));
            assertEquals(0, requests.get());
        } finally { server.stop(0); }
    }

    @Test
    void requiresSavedPlanAndExplicitOriginArguments() {
        assertThrows(IllegalArgumentException.class, () -> InvariantExecutionExample.main(new String[0]));
        assertThrows(IllegalArgumentException.class, () -> InvariantExecutionExample.main(new String[] {"plan"}));
    }
}

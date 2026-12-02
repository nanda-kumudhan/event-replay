package io.eventreplay.example.orders;

import io.eventreplay.core.JsonSupport;
import io.eventreplay.generation.ExecutionPlan;
import io.eventreplay.reduction.CandidateResult;
import io.eventreplay.reduction.ReductionReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FailureReductionExampleTest {
    @TempDir Path directory;

    @Test
    void reducesThroughActualHttpAndInvariantsWithFreshFixturesAndIndependentReplay() throws Exception {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), FailureReductionExample.class.getName(), directory.toString())
                .redirectOutput(directory.resolve("stdout.json").toFile()).redirectError(directory.resolve("stderr.txt").toFile()).start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "fixture example exceeded its verification timeout");
            assertEquals(0, process.exitValue(), Files.readString(directory.resolve("stderr.txt")));
            String summary = Files.readString(directory.resolve("stderr.txt"));
            assertTrue(summary.contains("FIXTURE  deliberately faulty"));
            assertTrue(summary.contains("10 -> 4 (60.0% removed)"));
            assertTrue(summary.contains("final replay: VERIFIED"));
            assertTrue(summary.contains("1-minimal at fixed timing; not proven globally shortest"));
            assertTrue(summary.contains("4/4 single removals rejected"));
            var mapper = JsonSupport.newMapper();
            var report = mapper.readValue(Files.readAllBytes(directory.resolve("reduction-report.json")), ReductionReport.class);
            assertEquals(report, mapper.readValue(Files.readAllBytes(directory.resolve("stdout.json")), ReductionReport.class));
            assertEquals(10, report.originalDeliveryCount());
            assertEquals(4, report.reducedDeliveryCount());
            assertEquals(60.0, report.reductionPercentage());
            assertEquals(List.of(1, 3, 6, 9), report.retainedPositions());
            assertEquals(List.of(5L, 15L, 30L, 45L), report.reproducer().deliveries().stream().map(d -> d.offsetMillis()).toList());
            assertEquals(ReductionReport.Minimality.ONE_MINIMAL_FIXED_TIMING, report.minimality());
            assertEquals(ReductionReport.Verification.VERIFIED, report.finalVerification());
            assertEquals(FailureReductionExample.TARGET, report.target());
            assertTrue(report.target().matches(report.finalEvidence().evidence()));
            var saved = mapper.readValue(Files.readAllBytes(directory.resolve("reduced-plan.json")), ExecutionPlan.class);
            assertEquals(report.reproducer(), saved);
            var replay = mapper.readValue(Files.readAllBytes(directory.resolve("independent-replay.json")), CandidateResult.class);
            assertEquals(CandidateResult.Outcome.REPRODUCED, replay.outcome());
            assertTrue(report.target().matches(replay.evidence()));
            var audit = mapper.readValue(Files.readAllBytes(directory.resolve("independent-removals.json")), CandidateResult[].class);
            assertEquals(4, audit.length);
            for (var checked : audit) assertEquals(CandidateResult.Outcome.NOT_REPRODUCED, checked.outcome());
        } finally { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
    }
}

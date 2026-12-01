package io.eventreplay.example.orders;

import io.eventreplay.execution.ExecutionOptions;
import io.eventreplay.execution.HttpEventTransport;
import io.eventreplay.execution.PlanExecutor;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.invariant.InvariantExecutionReport;
import io.eventreplay.invariant.InvariantExecutor;
import io.eventreplay.invariant.InvariantStatus;
import io.eventreplay.scenario.ScenarioLoader;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FaultyFixtureTest {
    @Test
    void detectsDeliberatelyFaultyDuplicateCaptureOverActualHttp() throws Exception {
        var report = execute(FaultyOrderServiceFixture.Fault.DUPLICATE_CAPTURE);
        assertEquals(InvariantStatus.VIOLATION, report.status());
        var result = report.invariants().get(1);
        assertEquals("payments.captured-exceeds-authorised.v1", result.failureClassification());
        assertEquals("25", new java.math.BigDecimal(result.evidence().get("paymentCapturedAmount")).stripTrailingZeros().toPlainString());
        assertEquals(4, report.execution().deliveries().size());
        assertTrue(report.execution().deliveries().getLast().responseBody().contains("\"duplicate\":true"));
    }

    @Test
    void detectsDeliberatelyInconsistentOrderAndPaymentStates() throws Exception {
        var report = execute(FaultyOrderServiceFixture.Fault.INCONSISTENT_STATES);
        assertEquals(InvariantStatus.VIOLATION, report.status());
        assertEquals("orders.paid-without-captured-payment.v1", report.invariants().getFirst().failureClassification());
    }

    @Test
    void unavailableEvidenceIsInconclusiveEvenWithSuccessfulDeliveries() throws Exception {
        var report = execute(FaultyOrderServiceFixture.Fault.UNAVAILABLE_STATE);
        assertEquals(InvariantStatus.INCONCLUSIVE, report.status());
        assertTrue(report.invariants().stream().allMatch(r -> r.status() == InvariantStatus.INCONCLUSIVE));
        assertTrue(report.execution().deliveries().stream().allMatch(r -> r.httpStatus() == 200));
    }

    static InvariantExecutionReport execute(FaultyOrderServiceFixture.Fault fault) throws Exception {
        var plan = new SequenceGenerator().generate(new ScenarioLoader().load(Path.of("examples/order-payment-capture.yaml")));
        var options = ExecutionOptions.defaults();
        try (var fixture = new FaultyOrderServiceFixture(fault);
             var transport = new HttpEventTransport(fixture.origin().resolve("events"), options);
             var inspector = new OrderServiceInspector(fixture.origin(), InspectionOptions.defaults())) {
            return new InvariantExecutor<>(new PlanExecutor(), OrderInvariants.registry(), inspector).execute(plan, transport, options);
        }
    }
}

package io.eventreplay.reduction;

import io.eventreplay.example.OrderEventsExample;
import io.eventreplay.execution.*;
import io.eventreplay.generation.SequenceGenerator;
import io.eventreplay.invariant.*;
import io.eventreplay.scenario.MutationConfig;
import io.eventreplay.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FailureSignatureTest {
    private static final InvariantResult FAILURE = violation("payments.bounded", "payments.exceeded.v1", Map.of("paymentId", "p1", "amount", "25"));
    private static final FailureSignature TARGET = FailureSignature.from(FAILURE, List.of("paymentId"));

    @Test
    void identityIncludesSelectedEntityButNotDescriptionsOrAmounts() {
        assertTrue(TARGET.matches(violation("payments.bounded", "payments.exceeded.v1", Map.of("paymentId", "p1", "amount", "100"))));
        assertFalse(TARGET.matches(violation("orders.valid", "payments.exceeded.v1", Map.of("paymentId", "p1"))));
        assertFalse(TARGET.matches(violation("payments.bounded", "payments.other.v1", Map.of("paymentId", "p1"))));
        assertFalse(TARGET.matches(violation("payments.bounded", "payments.exceeded.v1", Map.of("paymentId", "p2"))));
        assertThrows(UnsupportedOperationException.class, () -> TARGET.affectedEntities().clear());
    }

    @Test
    void selectionIsExplicitWhenThereAreMultipleViolations() {
        var other = violation("orders.valid", "orders.bad.v1", Map.of("orderId", "o1"));
        var report = report(List.of(other, FAILURE), false);
        assertEquals(CandidateResult.Outcome.REPRODUCED, CandidateResult.from(report, TARGET).outcome());
        var otherTarget = FailureSignature.from(other, List.of("orderId"));
        assertEquals(other, CandidateResult.from(report, otherTarget).evidence());
    }

    @Test
    void differentFailureOrEntityIsNotReproductionAndMissingEvidenceIsInconclusive() {
        var different = violation("payments.bounded", "payments.exceeded.v1", Map.of("paymentId", "p2"));
        assertEquals(CandidateResult.Outcome.NOT_REPRODUCED, CandidateResult.from(report(List.of(different), false), TARGET).outcome());
        var missing = violation("payments.bounded", "payments.exceeded.v1", Map.of());
        assertEquals(CandidateResult.Outcome.INCONCLUSIVE, CandidateResult.from(report(List.of(missing), false), TARGET).outcome());
        var unavailable = new InvariantResult("payments.bounded", InvariantStatus.INCONCLUSIVE, "offline", "bounded", Map.of(), "inspection.unavailable");
        assertEquals(CandidateResult.Outcome.INCONCLUSIVE, CandidateResult.from(report(List.of(unavailable), false), TARGET).outcome());
    }

    @Test
    void incompleteExecutionIsNeverAcceptedEvenWithViolationEvidence() {
        assertEquals(CandidateResult.Outcome.INCONCLUSIVE, CandidateResult.from(report(List.of(FAILURE), true), TARGET).outcome());
        assertThrows(IllegalArgumentException.class, () -> new CandidateResult(CandidateResult.Outcome.REPRODUCED, null, null, "missing evidence"));
    }

    @Test
    void signatureCanOnlyBeSelectedFromConfirmedEvidence() {
        assertThrows(IllegalArgumentException.class, () -> FailureSignature.from(FAILURE, List.of("unknownId")));
        var pass = new InvariantResult("payments.bounded", InvariantStatus.PASS, "ok", "bounded", Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> FailureSignature.from(pass, List.of()));
    }

    private static InvariantExecutionReport report(List<InvariantResult> checks, boolean partial) {
        var plan = new SequenceGenerator().generate(new Scenario("signatures", 1, OrderEventsExample.events(), new MutationConfig(false, 0, 0),
                checks.stream().map(InvariantResult::invariantId).toList()));
        var transport = new EventTransport() {
            public URI endpoint() { return URI.create("http://127.0.0.1:8080/events"); }
            public TransportResult send(io.eventreplay.core.Event event, Duration timeout) {
                return partial ? new TransportResult(DeliveryOutcome.TRANSPORT_FAILURE, null, "", "offline") : new TransportResult(DeliveryOutcome.SUCCESS, 200, "ok", null);
            }
        };
        var execution = new PlanExecutor().execute(plan, transport, ExecutionOptions.defaults());
        InvariantStatus status = partial || checks.stream().anyMatch(r -> r.status() == InvariantStatus.INCONCLUSIVE)
                ? InvariantStatus.INCONCLUSIVE : InvariantStatus.VIOLATION;
        return new InvariantExecutionReport(execution, checks, status);
    }

    static InvariantResult violation(String id, String classification, Map<String, String> evidence) {
        return new InvariantResult(id, InvariantStatus.VIOLATION, "observed invalid state", "business rule holds", evidence, classification);
    }
}

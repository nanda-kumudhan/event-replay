package io.eventreplay.example;

import io.eventreplay.core.Event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A fixed, fictional sequence; no delivery or payment processing occurs. */
public final class OrderEventsExample {
    private OrderEventsExample() {
    }

    public static List<Event> events() {
        String orderId = "order-demo-001";
        return List.of(
                new Event(
                        UUID.fromString("00000000-0000-4000-8000-000000000001"),
                        "order.created",
                        Instant.parse("2026-01-01T12:00:00Z"),
                        Map.of("orderId", orderId,
                                "items", List.of(Map.of("sku", "fictional-notebook", "quantity", 2)))),
                new Event(
                        UUID.fromString("00000000-0000-4000-8000-000000000002"),
                        "payment.authorised",
                        Instant.parse("2026-01-01T12:00:01Z"),
                        Map.of("orderId", orderId,
                                "paymentId", "payment-demo-001",
                                "amount", new BigDecimal("12.50"),
                                "currency", "GBP")));
    }

    public static void main(String[] args) {
        events().forEach(System.out::println);
    }
}

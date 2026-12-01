package io.eventreplay.example;

import io.eventreplay.core.Event;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderEventsExampleTest {
    @Test
    void producesARepeatableFictionalOrderAndPaymentSequence() {
        List<Event> events = OrderEventsExample.events();
        Event order = events.getFirst();
        Event payment = events.getLast();

        assertEquals(2, events.size());
        assertEquals(events, OrderEventsExample.events());
        assertEquals("order.created", order.type());
        assertEquals("payment.authorised", payment.type());
        assertNotEquals(order.eventId(), payment.eventId());
        assertEquals(order.payload().get("orderId"), payment.payload().get("orderId"));
        assertTrue(payment.timestamp().isAfter(order.timestamp()));
        assertEquals("payment-demo-001", payment.payload().get("paymentId"));
    }
}

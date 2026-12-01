package io.eventreplay.sample;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public final class OrderController {
    private final OrderService service;

    public OrderController(OrderService service) {
        this.service = service;
    }

    @PostMapping(value = "/events", consumes = "application/json", produces = "application/json")
    public OrderService.Receipt receive(@RequestBody IncomingEvent event) {
        return service.receive(event);
    }

    @GetMapping("/orders/{orderId}")
    public Order order(@PathVariable String orderId) {
        return service.order(orderId);
    }

    @GetMapping("/payments/{paymentId}")
    public Payment payment(@PathVariable String paymentId) {
        return service.payment(paymentId);
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}

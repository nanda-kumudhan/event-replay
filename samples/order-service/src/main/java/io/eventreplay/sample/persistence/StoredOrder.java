package io.eventreplay.sample.persistence;

import io.eventreplay.sample.Order;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "orders")
public class StoredOrder {
    @Id @Column(name = "order_id", length = 128)
    private String orderId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private Order.State state;
    @Column(name = "payment_id", length = 128)
    private String paymentId;
    @Column(length = 3)
    private String currency;
    @Column(name = "captured_amount", nullable = false, precision = 18, scale = 2)
    private BigDecimal capturedAmount;

    protected StoredOrder() { }

    public StoredOrder(Order order) {
        orderId = order.orderId();
        state = order.state();
        paymentId = order.paymentId();
        currency = order.currency();
        capturedAmount = order.capturedAmount();
    }

    public Order snapshot() {
        return new Order(orderId, state, paymentId, currency, capturedAmount);
    }
}

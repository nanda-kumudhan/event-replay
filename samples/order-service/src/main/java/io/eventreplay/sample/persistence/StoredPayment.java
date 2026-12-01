package io.eventreplay.sample.persistence;

import io.eventreplay.sample.Payment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "payments")
public class StoredPayment {
    @Id @Column(name = "payment_id", length = 128)
    private String paymentId;
    @Column(name = "order_id", nullable = false, length = 128)
    private String orderId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private Payment.State state;
    @Column(nullable = false, length = 3)
    private String currency;
    @Column(name = "authorised_amount", nullable = false, precision = 18, scale = 2)
    private BigDecimal authorisedAmount;
    @Column(name = "captured_amount", nullable = false, precision = 18, scale = 2)
    private BigDecimal capturedAmount;

    protected StoredPayment() { }

    public StoredPayment(Payment payment) {
        paymentId = payment.paymentId();
        orderId = payment.orderId();
        state = payment.state();
        currency = payment.currency();
        authorisedAmount = payment.authorisedAmount();
        capturedAmount = payment.capturedAmount();
    }

    public Payment snapshot() {
        return new Payment(paymentId, orderId, state, currency, authorisedAmount, capturedAmount);
    }
}

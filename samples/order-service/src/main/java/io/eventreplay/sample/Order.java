package io.eventreplay.sample;

import java.math.BigDecimal;

public record Order(String orderId, State state, String paymentId, String currency, BigDecimal capturedAmount) {
    public enum State { CREATED, PAYMENT_AUTHORISED, PAID }
}

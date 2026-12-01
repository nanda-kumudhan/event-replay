package io.eventreplay.sample;

import java.math.BigDecimal;

public record Payment(String paymentId, String orderId, State state, String currency,
                      BigDecimal authorisedAmount, BigDecimal capturedAmount) {
    public enum State { AUTHORISED, CAPTURED }
}

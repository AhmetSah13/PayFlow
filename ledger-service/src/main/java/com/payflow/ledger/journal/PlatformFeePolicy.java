package com.payflow.ledger.journal;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Simulated platform fee: {@code amount x rate}, rounded HALF_UP to 2 decimals. */
@Component
public class PlatformFeePolicy {

    private static final int SCALE = 2;

    private final BigDecimal rate;

    public PlatformFeePolicy(@Value("${payflow.ledger.platform-fee-rate:0.02}") BigDecimal rate) {
        if (rate.signum() < 0 || rate.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("Platform fee rate must be in [0, 1): " + rate);
        }
        this.rate = rate;
    }

    public BigDecimal feeFor(BigDecimal amount) {
        return amount.multiply(rate).setScale(SCALE, RoundingMode.HALF_UP);
    }
}

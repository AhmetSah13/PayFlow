package com.payflow.payment.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Monetary rules for PayFlow. Client amounts are never rounded: a value with more than two
 * decimals is rejected by validation, so normalisation to scale 2 is always exact.
 */
public final class MoneyRules {

    public static final String CURRENCY = "TRY";
    public static final int SCALE = 2;
    /** Bean Validation needs literals; keep these in sync with the numeric limits below. */
    public static final String MIN_AMOUNT = "0.01";
    public static final String MAX_AMOUNT = "1000000.00";
    public static final int MAX_INTEGER_DIGITS = 7;

    private MoneyRules() {
    }

    /** Normalises to scale 2; throws {@link ArithmeticException} if rounding would be required. */
    public static BigDecimal normalize(BigDecimal amount) {
        return amount.setScale(SCALE, RoundingMode.UNNECESSARY);
    }
}

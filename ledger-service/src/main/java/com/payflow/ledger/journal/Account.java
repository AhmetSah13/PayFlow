package com.payflow.ledger.journal;

public enum Account {
    /** Funds captured from the payer, awaiting settlement. */
    CLEARING,
    /** Amount owed to the merchant. */
    MERCHANT_PAYABLE,
    /** PayFlow's simulated platform fee. */
    PLATFORM_FEE_REVENUE
}

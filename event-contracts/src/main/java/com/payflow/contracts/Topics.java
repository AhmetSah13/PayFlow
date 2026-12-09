package com.payflow.contracts;

/**
 * Kafka topic names. Every message is keyed by the payment id, so all events of one payment
 * (including its refund) land on the same partition. There is no ordering across topics.
 */
public final class Topics {

    /** Payment and refund lifecycle events (producer: Payment Service). */
    public static final String PAYMENT_EVENTS = "payflow.payment-events";
    /** Ledger outcomes (producer: Ledger Service). */
    public static final String LEDGER_EVENTS = "payflow.ledger-events";
    /** Dead letter topics must have at least as many partitions as their source topic. */
    public static final int PARTITIONS = 3;
    private static final String DEAD_LETTER_SUFFIX = "-dlt";

    private Topics() {
    }

    public static String deadLetterTopic(String topic) {
        return topic + DEAD_LETTER_SUFFIX;
    }
}

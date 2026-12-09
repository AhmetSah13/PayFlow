package com.payflow.payment.saga;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.payflow.payment.payment.PaymentService;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Process-local counters of final payment and refund outcomes. A counter is incremented only after the transaction
 * that decided the outcome has committed. They show activity since the service started (they reset on restart);
 * they are not financial totals, which only the ledger and the payment records provide.
 * <p>
 * Labels are fixed, low-cardinality values: never payment, merchant, event or correlation ids.
 */
@Component
class OutcomeMetrics {

    private static final String PAYMENTS = "payflow.payments.completed";
    private static final String REFUNDS = "payflow.refunds.completed";

    private final Counter paymentSucceeded;
    private final Counter paymentDeclined;
    private final Counter paymentLedgerRejected;
    private final Counter paymentFailedOther;
    private final Counter refundSucceeded;
    private final Counter refundFailed;

    OutcomeMetrics(MeterRegistry registry) {
        // Registered up front so every series exists (as 0) from the first scrape.
        paymentSucceeded = payments(registry, "succeeded", "none");
        paymentDeclined = payments(registry, "failed", "declined");
        paymentLedgerRejected = payments(registry, "failed", "ledger_rejected");
        paymentFailedOther = payments(registry, "failed", "other");
        refundSucceeded = refunds(registry, "succeeded");
        refundFailed = refunds(registry, "failed");
    }

    void paymentSucceeded() {
        afterCommit(paymentSucceeded);
    }

    void paymentFailed(String failureReason) {
        if (PaymentService.DECLINED_REASON.equals(failureReason)) {
            afterCommit(paymentDeclined);
        } else if (failureReason != null && failureReason.startsWith(LedgerOutcomeHandler.LEDGER_REJECTED_PREFIX)) {
            afterCommit(paymentLedgerRejected);
        } else {
            afterCommit(paymentFailedOther);
        }
    }

    void refundSucceeded() {
        afterCommit(refundSucceeded);
    }

    void refundFailed() {
        afterCommit(refundFailed);
    }

    private static void afterCommit(Counter counter) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            counter.increment();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment();
            }
        });
    }

    private static Counter payments(MeterRegistry registry, String outcome, String reason) {
        return Counter.builder(PAYMENTS)
                .description("Payments that reached a final state (process-local, since service start)")
                .tag("outcome", outcome)
                .tag("reason", reason)
                .register(registry);
    }

    private static Counter refunds(MeterRegistry registry, String outcome) {
        return Counter.builder(REFUNDS)
                .description("Refunds that reached a final state (process-local, since service start)")
                .tag("outcome", outcome)
                .register(registry);
    }
}

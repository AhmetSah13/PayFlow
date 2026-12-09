package com.payflow.payment.saga;

import org.springframework.stereotype.Component;

import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.payment.PaymentAuthorized;
import com.payflow.contracts.payment.PaymentFailed;
import com.payflow.contracts.payment.PaymentSucceeded;
import com.payflow.contracts.payment.RefundFailed;
import com.payflow.contracts.payment.RefundRequested;
import com.payflow.contracts.payment.RefundSucceeded;
import com.payflow.payment.outbox.EventOutbox;
import com.payflow.payment.payment.Payment;
import com.payflow.payment.refund.Refund;

/**
 * Payment Service events, written to the outbox in the caller's transaction. Key = payment id; the correlation id
 * is the payment id for payment events and the refund id for refund events. Every final outcome passes through
 * here exactly once, so the outcome metrics are recorded here as well (after commit).
 */
@Component
public class PaymentEvents {

    private final EventOutbox outbox;
    private final OutcomeMetrics metrics;

    PaymentEvents(EventOutbox outbox, OutcomeMetrics metrics) {
        this.outbox = outbox;
        this.metrics = metrics;
    }

    public void paymentAuthorized(Payment payment) {
        payment(payment, EventTypes.PAYMENT_AUTHORIZED,
                new PaymentAuthorized(payment.getId(), payment.getAmount(), payment.getCurrency()));
    }

    public void paymentSucceeded(Payment payment) {
        payment(payment, EventTypes.PAYMENT_SUCCEEDED,
                new PaymentSucceeded(payment.getId(), payment.getAmount(), payment.getCurrency()));
        metrics.paymentSucceeded();
    }

    public void paymentFailed(Payment payment) {
        payment(payment, EventTypes.PAYMENT_FAILED, new PaymentFailed(payment.getId(), payment.getAmount(),
                payment.getCurrency(), payment.getFailureReason()));
        metrics.paymentFailed(payment.getFailureReason());
    }

    public void refundRequested(Refund refund) {
        refund(refund, EventTypes.REFUND_REQUESTED,
                new RefundRequested(refund.getId(), refund.getPaymentId(), refund.getAmount(), refund.getCurrency()));
    }

    public void refundSucceeded(Refund refund) {
        refund(refund, EventTypes.REFUND_SUCCEEDED,
                new RefundSucceeded(refund.getId(), refund.getPaymentId(), refund.getAmount(), refund.getCurrency()));
        metrics.refundSucceeded();
    }

    public void refundFailed(Refund refund) {
        refund(refund, EventTypes.REFUND_FAILED, new RefundFailed(refund.getId(), refund.getPaymentId(),
                refund.getAmount(), refund.getCurrency(), refund.getFailureReason()));
        metrics.refundFailed();
    }

    private void payment(Payment payment, String type, Object payload) {
        outbox.append(Topics.PAYMENT_EVENTS, payment.getId(), type, payment.getId(), payment.getMerchantId(),
                payment.getId(), payload);
    }

    private void refund(Refund refund, String type, Object payload) {
        outbox.append(Topics.PAYMENT_EVENTS, refund.getPaymentId(), type, refund.getId(), refund.getMerchantId(),
                refund.getId(), payload);
    }
}

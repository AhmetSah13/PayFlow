package com.payflow.payment.saga;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.ledger.LedgerPosted;
import com.payflow.contracts.ledger.LedgerRejected;
import com.payflow.contracts.ledger.RefundLedgerPosted;
import com.payflow.contracts.ledger.RefundLedgerRejected;
import com.payflow.payment.messaging.InvalidEventException;
import com.payflow.payment.messaging.ProcessedEventRepository;
import com.payflow.payment.payment.Payment;
import com.payflow.payment.payment.PaymentRepository;
import com.payflow.payment.payment.PaymentStatus;
import com.payflow.payment.provider.AuthorizationStatus;
import com.payflow.payment.provider.SimulatedAuthorizationRepository;
import com.payflow.payment.provider.SimulatedPaymentProvider;
import com.payflow.payment.refund.Refund;
import com.payflow.payment.refund.RefundRepository;
import com.payflow.payment.refund.RefundStatus;

/**
 * Saga step in Payment Service: applies ledger outcomes to payments and refunds.
 * <p>
 * Each event is handled in one local transaction that inserts the processed-event marker, changes the state under
 * a row lock and writes the resulting final event to the outbox. A repeated event (same id) changes nothing.
 * State guards make stale or contradictory events harmless: only a PENDING payment/refund ever changes, and a
 * contradiction with a final state is logged and left for manual investigation (never auto-corrected).
 * Inconsistent identifiers throw {@link InvalidEventException} (dead letter topic, no state change).
 */
@Service
public class LedgerOutcomeHandler {

    public static final String LEDGER_REJECTED_PREFIX = "LEDGER_REJECTED:";
    private static final int MAX_REASON_LENGTH = 64;
    private static final Logger log = LoggerFactory.getLogger(LedgerOutcomeHandler.class);

    private final ProcessedEventRepository processedEvents;
    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final SimulatedAuthorizationRepository authorizations;
    private final SimulatedPaymentProvider provider;
    private final PaymentEvents events;
    private final Clock clock;

    LedgerOutcomeHandler(ProcessedEventRepository processedEvents, PaymentRepository payments,
            RefundRepository refunds, SimulatedAuthorizationRepository authorizations,
            SimulatedPaymentProvider provider, PaymentEvents events, Clock clock) {
        this.processedEvents = processedEvents;
        this.payments = payments;
        this.refunds = refunds;
        this.authorizations = authorizations;
        this.provider = provider;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public void handle(String messageKey, EventEnvelope<?> event) {
        if (processedEvents.insertIfAbsent(event.eventId(), event.eventType(), clock.instant()) == 0) {
            log.info("Duplicate event {} ({}) ignored", event.eventId(), event.eventType());
            return;
        }
        switch (event.payload()) {
            case LedgerPosted posted -> onLedgerPosted(messageKey, event, posted);
            case LedgerRejected rejected -> onLedgerRejected(messageKey, event, rejected);
            case RefundLedgerPosted posted -> onRefundLedgerPosted(messageKey, event, posted);
            case RefundLedgerRejected rejected -> onRefundLedgerRejected(messageKey, event, rejected);
            default -> throw new InvalidEventException("Unsupported payload " + event.payload().getClass());
        }
    }

    private void onLedgerPosted(String key, EventEnvelope<?> event, LedgerPosted posted) {
        requireSame("aggregateId", event.aggregateId(), posted.paymentId());
        Payment payment = lockPayment(key, event, posted.paymentId());
        requireSameMoney(payment.getAmount(), payment.getCurrency(), posted.amount(), posted.currency());
        switch (payment.getStatus()) {
            case PENDING -> {
                AuthorizationStatus authorization = authorizationStatus(payment.getId());
                if (authorization != AuthorizationStatus.AUTHORIZED) {
                    throw new InvalidEventException("LedgerPosted for payment " + payment.getId()
                            + " whose authorization is " + authorization);
                }
                payment.markSucceeded(clock.instant());
                events.paymentSucceeded(payment);
            }
            case SUCCEEDED -> log.info("Payment {} already SUCCEEDED; LedgerPosted {} ignored", payment.getId(),
                    event.eventId());
            case FAILED -> log.error("CONTRADICTION: ledger posted journal {} for FAILED payment {}; "
                    + "manual investigation required", posted.journalId(), payment.getId());
        }
    }

    /** Compensation: void the simulated authorization and fail the payment. Only a PENDING payment changes. */
    private void onLedgerRejected(String key, EventEnvelope<?> event, LedgerRejected rejected) {
        requireSame("aggregateId", event.aggregateId(), rejected.paymentId());
        Payment payment = lockPayment(key, event, rejected.paymentId());
        switch (payment.getStatus()) {
            case PENDING -> {
                provider.voidAuthorization(payment.getId());
                payment.markFailed(reason(rejected.reason()), clock.instant());
                events.paymentFailed(payment);
                log.warn("Payment {} compensated after ledger rejection {}", payment.getId(), rejected.reason());
            }
            case FAILED -> log.info("Payment {} already FAILED; LedgerRejected {} ignored", payment.getId(),
                    event.eventId());
            case SUCCEEDED -> log.error("CONTRADICTION: ledger rejected SUCCEEDED payment {} ({}); "
                    + "manual investigation required", payment.getId(), rejected.reason());
        }
    }

    private void onRefundLedgerPosted(String key, EventEnvelope<?> event, RefundLedgerPosted posted) {
        Refund refund = lockRefund(key, event, posted.refundId(), posted.paymentId());
        requireSameMoney(refund.getAmount(), refund.getCurrency(), posted.amount(), posted.currency());
        switch (refund.getStatus()) {
            case PENDING -> {
                refund.markSucceeded(clock.instant());
                events.refundSucceeded(refund);
            }
            case SUCCEEDED -> log.info("Refund {} already SUCCEEDED; event {} ignored", refund.getId(),
                    event.eventId());
            case FAILED -> log.error("CONTRADICTION: reversal journal {} exists for FAILED refund {}; "
                    + "manual investigation required", posted.journalId(), refund.getId());
        }
    }

    private void onRefundLedgerRejected(String key, EventEnvelope<?> event, RefundLedgerRejected rejected) {
        Refund refund = lockRefund(key, event, rejected.refundId(), rejected.paymentId());
        switch (refund.getStatus()) {
            case PENDING -> {
                refund.markFailed(reason(rejected.reason()), clock.instant());
                events.refundFailed(refund);
            }
            case FAILED -> log.info("Refund {} already FAILED; event {} ignored", refund.getId(), event.eventId());
            case SUCCEEDED -> log.error("CONTRADICTION: ledger rejected SUCCEEDED refund {} ({}); "
                    + "manual investigation required", refund.getId(), rejected.reason());
        }
    }

    private Payment lockPayment(String key, EventEnvelope<?> event, UUID paymentId) {
        requireKey(key, paymentId);
        Payment payment = payments.lockById(paymentId)
                .orElseThrow(() -> new InvalidEventException("Unknown payment " + paymentId));
        requireSame("merchantId", payment.getMerchantId(), event.merchantId());
        return payment;
    }

    private Refund lockRefund(String key, EventEnvelope<?> event, UUID refundId, UUID paymentId) {
        requireKey(key, paymentId);
        requireSame("aggregateId", event.aggregateId(), refundId);
        Refund refund = refunds.lockById(refundId)
                .orElseThrow(() -> new InvalidEventException("Unknown refund " + refundId));
        requireSame("paymentId", refund.getPaymentId(), paymentId);
        requireSame("merchantId", refund.getMerchantId(), event.merchantId());
        return refund;
    }

    private AuthorizationStatus authorizationStatus(UUID paymentId) {
        return authorizations.findByPaymentId(paymentId).map(a -> a.getStatus()).orElse(null);
    }

    private static void requireKey(String key, UUID paymentId) {
        if (!paymentId.toString().equals(key)) {
            throw new InvalidEventException("Message key " + key + " does not match payment " + paymentId);
        }
    }

    private static void requireSame(String field, UUID expected, UUID actual) {
        if (!expected.equals(actual)) {
            throw new InvalidEventException("Inconsistent " + field + ": expected " + expected + ", was " + actual);
        }
    }

    private static void requireSameMoney(BigDecimal amount, String currency, BigDecimal eventAmount,
            String eventCurrency) {
        if (amount.compareTo(eventAmount) != 0 || !currency.equals(eventCurrency)) {
            throw new InvalidEventException("Event amount " + eventAmount + " " + eventCurrency
                    + " does not match " + amount + " " + currency);
        }
    }

    private static String reason(String ledgerReason) {
        String reason = LEDGER_REJECTED_PREFIX + ledgerReason;
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }
}

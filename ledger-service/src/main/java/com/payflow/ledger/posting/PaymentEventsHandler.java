package com.payflow.ledger.posting;

import java.time.Clock;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.ledger.LedgerPosted;
import com.payflow.contracts.ledger.LedgerRejected;
import com.payflow.contracts.ledger.RefundLedgerPosted;
import com.payflow.contracts.ledger.RefundLedgerRejected;
import com.payflow.contracts.payment.PaymentAuthorized;
import com.payflow.contracts.payment.RefundRequested;
import com.payflow.ledger.journal.Account;
import com.payflow.ledger.journal.Journal;
import com.payflow.ledger.journal.LedgerRejectedException;
import com.payflow.ledger.journal.LedgerService;
import com.payflow.ledger.messaging.InvalidEventException;
import com.payflow.ledger.messaging.ProcessedEventRepository;
import com.payflow.ledger.outbox.EventOutbox;

/**
 * Posts journals for payment events. One local transaction per event: processed-event marker, journal and the
 * outcome event in the outbox commit together. The outcome is either a posting confirmation or a definitive
 * business rejection; technical failures propagate and are retried by the listener container (no event).
 */
@Service
public class PaymentEventsHandler {

    static final String CONFLICTING_DUPLICATE = "CONFLICTING_DUPLICATE";
    private static final Logger log = LoggerFactory.getLogger(PaymentEventsHandler.class);

    private final ProcessedEventRepository processedEvents;
    private final LedgerService ledger;
    private final EventOutbox outbox;
    private final Clock clock;

    PaymentEventsHandler(ProcessedEventRepository processedEvents, LedgerService ledger, EventOutbox outbox,
            Clock clock) {
        this.processedEvents = processedEvents;
        this.ledger = ledger;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public void handle(String messageKey, EventEnvelope<?> event) {
        if (processedEvents.insertIfAbsent(event.eventId(), event.eventType(), clock.instant()) == 0) {
            log.info("Duplicate event {} ({}) ignored", event.eventId(), event.eventType());
            return;
        }
        switch (event.payload()) {
            case PaymentAuthorized authorized -> onPaymentAuthorized(messageKey, event, authorized);
            case RefundRequested requested -> onRefundRequested(messageKey, event, requested);
            default -> throw new InvalidEventException("Unsupported payload " + event.payload().getClass());
        }
    }

    private void onPaymentAuthorized(String key, EventEnvelope<?> event, PaymentAuthorized authorized) {
        UUID paymentId = authorized.paymentId();
        requireKey(key, paymentId);
        requireSame("aggregateId", event.aggregateId(), paymentId);
        try {
            Journal journal = ledger.recordPayment(new LedgerService.PaymentPosting(paymentId, event.merchantId(),
                    authorized.amount(), authorized.currency()));
            outbox.append(Topics.LEDGER_EVENTS, paymentId, EventTypes.LEDGER_POSTED, paymentId, event.merchantId(),
                    event.correlationId(), new LedgerPosted(paymentId, journal.getId(),
                            journal.accountTotal(Account.CLEARING), journal.accountTotal(Account.PLATFORM_FEE_REVENUE),
                            journal.accountTotal(Account.MERCHANT_PAYABLE), journal.getCurrency()));
        } catch (LedgerRejectedException rejection) {
            rejectionMustBeCommittable(rejection);
            log.warn("Ledger rejected payment {}: {}", paymentId, rejection.reason());
            outbox.append(Topics.LEDGER_EVENTS, paymentId, EventTypes.LEDGER_REJECTED, paymentId, event.merchantId(),
                    event.correlationId(), new LedgerRejected(paymentId, rejection.reason()));
        }
    }

    private void onRefundRequested(String key, EventEnvelope<?> event, RefundRequested requested) {
        UUID paymentId = requested.paymentId();
        UUID refundId = requested.refundId();
        requireKey(key, paymentId);
        requireSame("aggregateId", event.aggregateId(), refundId);
        try {
            Journal reversal = ledger.recordRefundReversal(
                    new LedgerService.RefundReversal(refundId, paymentId, event.merchantId()),
                    requested.amount(), requested.currency());
            outbox.append(Topics.LEDGER_EVENTS, paymentId, EventTypes.REFUND_LEDGER_POSTED, refundId,
                    event.merchantId(), event.correlationId(), new RefundLedgerPosted(refundId, paymentId,
                            reversal.getId(), reversal.accountTotal(Account.CLEARING), reversal.getCurrency()));
        } catch (LedgerRejectedException rejection) {
            rejectionMustBeCommittable(rejection);
            log.warn("Ledger rejected refund {}: {}", refundId, rejection.reason());
            outbox.append(Topics.LEDGER_EVENTS, paymentId, EventTypes.REFUND_LEDGER_REJECTED, refundId,
                    event.merchantId(), event.correlationId(),
                    new RefundLedgerRejected(refundId, paymentId, rejection.reason()));
        }
    }

    /**
     * A rejection event must only be committed if the transaction is still healthy and the rejection really means
     * "nothing was posted". A conflicting duplicate means a journal for this operation already exists with other
     * values: that is an invalid message, not a reason to fail (and compensate) the payment. A rollback-only
     * transaction (e.g. after a constraint violation from a concurrent posting) is retried instead of losing the
     * outcome event silently at commit.
     */
    private static void rejectionMustBeCommittable(LedgerRejectedException rejection) {
        if (CONFLICTING_DUPLICATE.equals(rejection.reason())) {
            throw new InvalidEventException(rejection.getMessage(), rejection);
        }
        if (TransactionAspectSupport.currentTransactionStatus().isRollbackOnly()) {
            throw new IllegalStateException("Transaction is rollback-only after rejection; retrying", rejection);
        }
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
}

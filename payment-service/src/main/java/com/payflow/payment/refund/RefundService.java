package com.payflow.payment.refund;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.payflow.payment.error.ApiException;
import com.payflow.payment.idempotency.IdempotencyOperation;
import com.payflow.payment.idempotency.IdempotencyService;
import com.payflow.payment.payment.CreationResult;
import com.payflow.payment.payment.Payment;
import com.payflow.payment.payment.PaymentErrors;
import com.payflow.payment.payment.PaymentRepository;
import com.payflow.payment.payment.PaymentStatus;
import com.payflow.payment.saga.PaymentEvents;

/**
 * Full refund requests. Three layers protect against double refunds:
 * a row lock on the payment (serializes concurrent requests), an eligibility check under that lock,
 * and a partial unique index allowing only one PENDING or SUCCEEDED refund per payment.
 * The refund and its {@code RefundRequested} outbox event are committed together; the refund stays PENDING until
 * the ledger reversal outcome arrives (see {@code com.payflow.payment.saga}).
 */
@Service
public class RefundService {

    private static final Set<RefundStatus> ACTIVE_STATUSES = EnumSet.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED);

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final IdempotencyService idempotency;
    private final PaymentEvents events;
    private final TransactionTemplate transaction;
    private final Clock clock;

    RefundService(PaymentRepository payments, RefundRepository refunds, IdempotencyService idempotency,
            PaymentEvents events, TransactionTemplate transaction, Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.idempotency = idempotency;
        this.events = events;
        this.transaction = transaction;
        this.clock = clock;
    }

    public CreationResult<Refund> requestFullRefund(UUID merchantId, UUID paymentId, String idempotencyKey) {
        String fingerprint = IdempotencyService.fingerprint("paymentId=" + paymentId);
        try {
            return transaction.execute(status -> {
                // Lock first: concurrent requests for this payment wait here and then see each other's results.
                Payment payment = payments.findForUpdate(paymentId, merchantId).orElseThrow(PaymentErrors::notFound);

                Optional<Refund> replay = findReplay(merchantId, idempotencyKey, fingerprint);
                if (replay.isPresent()) {
                    return new CreationResult<>(replay.get(), true);
                }
                if (payment.getStatus() != PaymentStatus.SUCCEEDED) {
                    throw new ApiException(HttpStatus.CONFLICT, "payment-not-refundable", "Payment not refundable",
                            "Only successfully completed payments can be refunded; payment status is "
                                    + payment.getStatus() + ".");
                }
                if (refunds.existsByPaymentIdAndStatusIn(paymentId, ACTIVE_STATUSES)) {
                    throw alreadyRefunded();
                }
                Refund refund = refunds.save(Refund.requestFull(payment, clock.instant()));
                idempotency.record(merchantId, IdempotencyOperation.CREATE_REFUND, idempotencyKey, fingerprint,
                        refund.getId());
                events.refundRequested(refund);
                return new CreationResult<>(refund, false);
            });
        } catch (DataIntegrityViolationException constraintViolation) {
            // Same key used concurrently for a different payment, or the unique refund index fired.
            return findReplay(merchantId, idempotencyKey, fingerprint)
                    .map(existing -> new CreationResult<>(existing, true))
                    .orElseThrow(RefundService::alreadyRefunded);
        }
    }

    public Refund get(UUID merchantId, UUID refundId) {
        return refunds.findByIdAndMerchantId(refundId, merchantId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "refund-not-found", "Refund not found",
                        "No refund with this identifier exists for the authenticated merchant."));
    }

    private Optional<Refund> findReplay(UUID merchantId, String idempotencyKey, String fingerprint) {
        return idempotency.findExistingResource(merchantId, IdempotencyOperation.CREATE_REFUND, idempotencyKey,
                fingerprint).map(refunds::findById).map(Optional::orElseThrow);
    }

    private static ApiException alreadyRefunded() {
        return new ApiException(HttpStatus.CONFLICT, "refund-already-exists", "Refund already exists",
                "The payment already has a pending or successful refund.");
    }
}

package com.payflow.payment.payment;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.payflow.payment.idempotency.IdempotencyOperation;
import com.payflow.payment.idempotency.IdempotencyService;
import com.payflow.payment.provider.AuthorizationStatus;
import com.payflow.payment.provider.SimulatedAuthorization;
import com.payflow.payment.provider.SimulatedPaymentProvider;
import com.payflow.payment.saga.PaymentEvents;

/**
 * Payment creation in a single local transaction: the PENDING payment, its idempotency record, the simulated
 * authorization and the resulting outbox event ({@code PaymentAuthorized}, or {@code PaymentFailed} for a decline)
 * are committed together. There is therefore no state in which a payment exists without an authorization outcome
 * and its event. An authorized payment stays PENDING until the ledger confirms it (see the saga in
 * {@code com.payflow.payment.saga}); a declined payment is FAILED immediately and never reaches the ledger.
 */
@Service
public class PaymentService {

    public static final String DECLINED_REASON = "PAYMENT_DECLINED";

    private final PaymentRepository payments;
    private final IdempotencyService idempotency;
    private final SimulatedPaymentProvider provider;
    private final PaymentEvents events;
    private final TransactionTemplate transaction;
    private final Clock clock;

    PaymentService(PaymentRepository payments, IdempotencyService idempotency, SimulatedPaymentProvider provider,
            PaymentEvents events, TransactionTemplate transaction, Clock clock) {
        this.payments = payments;
        this.idempotency = idempotency;
        this.provider = provider;
        this.events = events;
        this.transaction = transaction;
        this.clock = clock;
    }

    public CreationResult<Payment> create(UUID merchantId, String idempotencyKey, CreatePaymentCommand command) {
        String fingerprint = IdempotencyService.fingerprint(command.canonicalForm());

        Optional<Payment> replay = findReplay(merchantId, idempotencyKey, fingerprint);
        if (replay.isPresent()) {
            return new CreationResult<>(replay.get(), true);
        }

        try {
            Payment created = transaction.execute(status -> {
                Payment payment = payments.save(Payment.createPending(merchantId, command.amount(),
                        command.currency(), command.paymentMethod(), command.description(), clock.instant()));
                // Flushes: a concurrent duplicate key fails here and rolls back the whole transaction.
                idempotency.record(merchantId, IdempotencyOperation.CREATE_PAYMENT, idempotencyKey, fingerprint,
                        payment.getId());
                authorize(payment);
                return payment;
            });
            return new CreationResult<>(created, false);
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            // Another request with the same key committed first; return its result (or 409 if it differs).
            return findReplay(merchantId, idempotencyKey, fingerprint)
                    .map(existing -> new CreationResult<>(existing, true))
                    .orElseThrow(() -> concurrentDuplicate);
        }
    }

    public Payment get(UUID merchantId, UUID paymentId) {
        return payments.findByIdAndMerchantId(paymentId, merchantId).orElseThrow(PaymentErrors::notFound);
    }

    public Page<Payment> list(UUID merchantId, Pageable pageable) {
        return payments.findByMerchantId(merchantId, pageable);
    }

    private void authorize(Payment payment) {
        SimulatedAuthorization authorization = provider.authorize(payment.getId(), payment.getAmount(),
                payment.getCurrency(), payment.getPaymentMethod());
        if (authorization.getStatus() == AuthorizationStatus.DECLINED) {
            payment.markFailed(DECLINED_REASON, clock.instant());
            events.paymentFailed(payment);
        } else {
            events.paymentAuthorized(payment);
        }
    }

    private Optional<Payment> findReplay(UUID merchantId, String idempotencyKey, String fingerprint) {
        return idempotency.findExistingResource(merchantId, IdempotencyOperation.CREATE_PAYMENT, idempotencyKey,
                fingerprint).map(payments::findById).map(Optional::orElseThrow);
    }
}

package com.payflow.ledger.journal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.payflow.ledger.merchant.MerchantVerifier;
import com.payflow.ledger.web.PageResponse;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Read-only ledger API, scoped to the caller's own merchant. There are no mutation endpoints. */
@RestController
@RequestMapping("/api/v1/ledger")
class LedgerController {

    private final LedgerService ledgerService;
    private final MerchantVerifier merchantVerifier;

    LedgerController(LedgerService ledgerService, MerchantVerifier merchantVerifier) {
        this.ledgerService = ledgerService;
        this.merchantVerifier = merchantVerifier;
    }

    @GetMapping("/entries")
    PageResponse<LedgerEntryResponse> entries(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        UUID merchantId = merchantVerifier.resolve(jwt).id();
        return PageResponse.from(ledgerService.entries(merchantId, PageRequest.of(page, size)),
                LedgerEntryResponse::from);
    }

    @GetMapping("/balance")
    BalanceResponse balance(@AuthenticationPrincipal Jwt jwt) {
        UUID merchantId = merchantVerifier.resolve(jwt).id();
        return new BalanceResponse(merchantId, LedgerService.SUPPORTED_CURRENCY,
                ledgerService.merchantPayableBalance(merchantId));
    }

    record LedgerEntryResponse(Long entryId, UUID journalId, JournalType journalType, String businessReference,
            UUID paymentId, UUID refundId, Account account, EntryDirection direction, BigDecimal amount,
            String currency, Instant createdAt) {

        static LedgerEntryResponse from(JournalEntry entry) {
            Journal journal = entry.getJournal();
            return new LedgerEntryResponse(entry.getId(), journal.getId(), journal.getType(),
                    journal.getBusinessReference(), journal.getPaymentId(), journal.getRefundId(), entry.getAccount(),
                    entry.getDirection(), entry.getAmount(), entry.getCurrency(), journal.getCreatedAt());
        }
    }

    record BalanceResponse(UUID merchantId, String currency, BigDecimal merchantPayable) {
    }
}
